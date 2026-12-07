/*
 * PSST (R-2701, F): the MatrixRTC session of the walkie-talkie through the app's existing call stack — the same Element
 * Call widget group calls use (the embedded Element Call, or the custom Element Call URL of the developer settings), the
 * same widget settings (CallWidgetSettingsProvider: per-participant E2EE keys, the .well-known rtc_foci, lk-jwt-service)
 * and the same Rust widget driver (room.getWidgetDriver), relayed the same way as the call screen does
 * (features/call/impl WebViewWidgetMessageInterceptor / CallScreenPresenter).
 *
 * Differences: the WebView has no window (no UI at all, it lives as long as the foreground service), the URL asks for
 * an audio-only session without lobby, header or controls (PsstPttWidgetUrl), only microphone capture is granted, and
 * the microphone is driven with the widget action `io.element.device_mute` ({"audio_enabled":…,"video_enabled":false}).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstptt.impl

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.net.toUri
import androidx.webkit.WebViewAssetLoader
import io.element.android.libraries.matrix.api.room.JoinedRoom
import io.element.android.libraries.matrix.api.widget.CallWidgetSettingsProvider
import io.element.android.libraries.matrix.api.widget.MatrixWidgetDriver
import io.element.android.libraries.psstptt.PsstPttWidgetUrl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** Element Call served from the app's assets (the element-call-embedded package of features/call/impl). */
private const val EMBEDDED_CALL_WIDGET_BASE_URL = "https://appassets.androidplatform.net/element-call/index.html"
private const val LISTENER_NAME = "elementX"
private const val REQUEST_PREFIX = "psst-ptt-"

class PttCallWidget(
    private val context: Context,
    private val room: JoinedRoom,
    private val callWidgetSettingsProvider: CallWidgetSettingsProvider,
    private val customBaseUrl: String?,
    private val userAgent: String,
    private val languageTag: String?,
    private val scope: CoroutineScope,
    private val listener: Listener,
) {
    interface Listener {
        /** The session was joined (`io.element.join`). */
        fun onJoined()

        /** The widget hung up or closed by itself. */
        fun onHangUp()

        /** The microphone state the widget reports or confirms. */
        fun onAudioReported(enabled: Boolean)

        fun onError(message: String)
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val requestCounter = AtomicInteger()
    private val fromWebView = MutableSharedFlow<String>(extraBufferCapacity = 64)
    private var webView: WebView? = null
    private var driver: MatrixWidgetDriver? = null
    private var jobs = emptyList<Job>()

    /** Builds the widget URL and driver, then loads Element Call. Main thread. */
    suspend fun start(): Result<Unit> = runCatching {
        val baseUrl = customBaseUrl ?: EMBEDDED_CALL_WIDGET_BASE_URL
        val info = room.info()
        val settings = callWidgetSettingsProvider.provide(
            baseUrl = baseUrl,
            widgetId = UUID.randomUUID().toString(),
            encrypted = info.isEncrypted ?: room.getUpdatedIsEncrypted().getOrDefault(true),
            direct = false,
            isAudioCall = true,
            hasActiveCall = info.hasRoomCall,
        )
        val url = room.generateWidgetWebViewUrl(
            widgetSettings = settings,
            clientId = UUID.randomUUID().toString(),
            languageTag = languageTag,
            theme = "dark",
        ).getOrThrow()
        val widgetDriver = room.getWidgetDriver(settings).getOrThrow()
        driver = widgetDriver
        val view = createWebView()
        webView = view
        jobs = listOf(
            widgetDriver.incomingMessages.onEach { message -> webView?.evaluateJavascript("postMessage($message, '*')", null) }.launchIn(scope),
            scope.launch { widgetDriver.run() },
            fromWebView.onEach(::onWidgetMessage).launchIn(scope),
        )
        view.loadUrl(PsstPttWidgetUrl.adapt(url))
    }

    /** `io.element.device_mute`: the microphone track on or muted, never video. */
    fun setAudioEnabled(enabled: Boolean) {
        send(
            action = "io.element.device_mute",
            data = buildJsonObject {
                put("audio_enabled", enabled)
                put("video_enabled", false)
            },
        )
    }

    /** Leaves the MatrixRTC session (the widget removes its membership). */
    fun hangUp() = send(action = "im.vector.hangup", data = JsonObject(emptyMap()))

    fun destroy() {
        jobs.forEach { it.cancel() }
        jobs = emptyList()
        runCatching { driver?.close() }
        driver = null
        webView?.let { view ->
            view.stopLoading()
            view.loadUrl("about:blank")
            view.destroy()
        }
        webView = null
    }

    private fun send(action: String, data: JsonObject) {
        val widgetId = driver?.id ?: return
        val message = buildJsonObject {
            put("api", "toWidget")
            put("widgetId", widgetId)
            put("requestId", REQUEST_PREFIX + requestCounter.incrementAndGet())
            put("action", action)
            put("data", data)
        }
        webView?.evaluateJavascript("postMessage($message, '*')", null)
    }

    private suspend fun onWidgetMessage(message: String) {
        val obj = runCatching { json.parseToJsonElement(message) as? JsonObject }.getOrNull()
        val api = obj?.string("api")
        val requestId = obj?.string("requestId").orEmpty()
        val response = obj?.get("response") as? JsonObject
        if (api == "toWidget" && requestId.startsWith(REQUEST_PREFIX)) {
            // The answer to one of our own requests: not for the driver.
            (response?.get("audio_enabled") as? JsonPrimitive)?.booleanOrNull?.let(listener::onAudioReported)
            return
        }
        driver?.send(message)
        if (api != "fromWidget" || response != null) return
        when (obj.string("action")) {
            "io.element.join" -> listener.onJoined()
            "im.vector.hangup", "io.element.close" -> listener.onHangUp()
            "io.element.device_mute" -> ((obj["data"] as? JsonObject)?.get("audio_enabled") as? JsonPrimitive)?.booleanOrNull?.let(listener::onAudioReported)
        }
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(): WebView {
        val view = WebView(context)
        with(view.settings) {
            javaScriptEnabled = true
            allowContentAccess = true
            allowFileAccess = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            @Suppress("DEPRECATION")
            databaseEnabled = true
            userAgentString = userAgent
        }
        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/", WebViewAssetLoader.AssetsPathHandler(context))
            .build()
        view.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                // As the call screen: relay the widget API messages of the page to the app.
                view.evaluateJavascript(
                    """
                        window.addEventListener('message', function(event) {
                            let data = event.data;
                            if (data && (data.response && data.api == "toWidget" || !data.response && data.api == "fromWidget")) {
                                $LISTENER_NAME.postMessage(JSON.stringify(data));
                            }
                        });
                    """.trimIndent(),
                    null,
                )
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: android.webkit.WebResourceError?) {
                if (view?.url == request?.url.toString()) listener.onError(error?.description?.toString().orEmpty())
                super.onReceivedError(view, request, error)
            }

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest): WebResourceResponse? =
                assetLoader.shouldInterceptRequest(request.url)

            @Suppress("OVERRIDE_DEPRECATION")
            override fun shouldInterceptRequest(view: WebView?, url: String): WebResourceResponse? = assetLoader.shouldInterceptRequest(url.toUri())
        }
        view.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                // Microphone only: the walkie-talkie never captures video.
                val audio = request.resources.filter { it == PermissionRequest.RESOURCE_AUDIO_CAPTURE }
                if (audio.isEmpty()) request.deny() else request.grant(audio.toTypedArray())
            }

            override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
                if (consoleMessage.messageLevel() == ConsoleMessage.MessageLevel.ERROR) Timber.tag("PsstPtt").w("EC: ${consoleMessage.message()}")
                return true
            }
        }
        view.addJavascriptInterface(
            object {
                @JavascriptInterface
                fun postMessage(json: String?) {
                    json?.let { fromWebView.tryEmit(it) }
                }
            },
            LISTENER_NAME,
        )
        return view
    }
}
