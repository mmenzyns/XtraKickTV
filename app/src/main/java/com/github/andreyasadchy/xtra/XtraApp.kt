package com.github.andreyasadchy.xtra

import android.annotation.SuppressLint
import android.app.Application
import android.os.Build
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebSettings
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.network.NetworkClient
import coil3.network.NetworkFetcher
import coil3.network.NetworkHeaders
import coil3.network.NetworkRequest
import coil3.network.NetworkResponse
import coil3.network.NetworkResponseBody
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.svg.SvgDecoder
import coil3.util.DebugLogger
import com.github.andreyasadchy.xtra.util.AuthStateHelper
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.DiagnosticLogger
import com.github.andreyasadchy.xtra.util.NetworkUtils
import com.github.andreyasadchy.xtra.util.WebSocketRuntime
import com.github.andreyasadchy.xtra.util.chat.StvCdnHealth
import com.github.andreyasadchy.xtra.util.coil.CacheControlCacheStrategy
import com.github.andreyasadchy.xtra.util.prefs
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Protocol
import okio.Buffer
import okio.buffer
import okio.source
import org.chromium.net.apihelpers.UploadDataProviders
import org.conscrypt.Conscrypt
import java.security.Security
import java.util.Locale

class XtraApp : Application(), SingletonImageLoader.Factory {

    private enum class KickImageHostTier {
        AUTHENTICATED_THUMBNAIL,
        PUBLIC_CDN,
    }

    companion object {
        lateinit var INSTANCE: Application
        @JvmField
        var showUnexpectedLogoutNoticeThisProcess = false

        /** Debug builds: the error of the last crash, shown when the app starts again. */
        const val CRASH_FILE = "last_crash.txt"

        private fun classifyKickImageUrl(url: String): KickImageHostTier? {
            val parsed = url.toHttpUrlOrNull() ?: return null
            if (!parsed.scheme.equals("https", ignoreCase = true)) return null
            return when {
                parsed.host.equals("stream.kick.com", ignoreCase = true) ||
                    parsed.host.equals("images.kick.com", ignoreCase = true) -> KickImageHostTier.AUTHENTICATED_THUMBNAIL
                parsed.host.equals("ext.cdn.kick.com", ignoreCase = true) ||
                    parsed.host.equals("files.kick.com", ignoreCase = true) ||
                    parsed.host.equals("content.kick.com", ignoreCase = true) ||
                    parsed.host.equals("static.kick.com", ignoreCase = true) -> KickImageHostTier.PUBLIC_CDN
                else -> null
            }
        }

        private fun mergeKickImageHeaders(
            requestHeaders: Map<String, List<String>>,
            extraHeaders: Map<String, String>?,
        ): List<Pair<String, String>> {
            val merged = ArrayList<Pair<String, String>>(requestHeaders.size + (extraHeaders?.size ?: 0))
            if (extraHeaders.isNullOrEmpty()) {
                requestHeaders.forEach { (key, values) ->
                    values.forEach { merged.add(key to it) }
                }
                return merged
            }
            val overriddenKeys = extraHeaders.keys.mapTo(HashSet(extraHeaders.size)) { it.lowercase(Locale.ROOT) }
            requestHeaders.forEach { (key, values) ->
                if (key.lowercase(Locale.ROOT) !in overriddenKeys) {
                    values.forEach { merged.add(key to it) }
                }
            }
            extraHeaders.forEach { (name, value) ->
                merged.add(name to value)
            }
            return merged
        }
    }

    lateinit var xtraModule: XtraModule

    override fun attachBaseContext(base: android.content.Context) {
        super.attachBaseContext(com.github.andreyasadchy.xtra.ui.view.TvUi.wrapTvContext(base))
    }

    override fun onCreate() {
        super.onCreate()
        // TV: the color of accent of the app, the ambiance color of the Xtra TV settings
        com.github.andreyasadchy.xtra.ui.tv.TvAccent.init(this)
        INSTANCE = this
        com.github.andreyasadchy.xtra.util.DiagnosticLogger.init(this)
        xtraModule = XtraModule(this)
        com.github.andreyasadchy.xtra.ui.tv.TvToast.init(this)
        com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.load(this)
        if (com.github.andreyasadchy.xtra.ui.view.TvUi.isTv(this)) {
            com.github.andreyasadchy.xtra.ui.tv.TvLauncherSyncWorker.schedule(this)
        }
        if (BuildConfig.DEBUG) {
            // debug builds: the error of a crash is kept, the app shows it when it starts again (no logcat needed)
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                try {
                    java.io.File(filesDir, CRASH_FILE).writeText(
                        "${java.util.Date()}\n${BuildConfig.VERSION_NAME}\n\n${android.util.Log.getStackTraceString(error)}"
                    )
                } catch (e: Exception) {
                }
                previous?.uncaughtException(thread, error)
            }
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val conscrypt = Conscrypt.newProvider()
            Security.insertProviderAt(conscrypt, 1)
        }
        var startedActivities = 0
        var userAgentWarmedUp = false
        registerActivityLifecycleCallbacks(
            object : ActivityLifecycleCallbacks {
                override fun onActivityStarted(activity: android.app.Activity) {
                    startedActivities += 1
                    WebSocketRuntime.isAppInForeground = startedActivities > 0
                    DiagnosticLogger.updateAppState(WebSocketRuntime.isAppInForeground)
                    if (!userAgentWarmedUp) {
                        userAgentWarmedUp = true
                        android.os.Looper.myQueue().addIdleHandler {
                            runCatching { WebSettings.getDefaultUserAgent(this@XtraApp) }
                            false
                        }
                    }
                }

                override fun onActivityStopped(activity: android.app.Activity) {
                    startedActivities = (startedActivities - 1).coerceAtLeast(0)
                    WebSocketRuntime.isAppInForeground = startedActivities > 0
                    DiagnosticLogger.updateAppState(WebSocketRuntime.isAppInForeground)
                }

                override fun onActivityCreated(activity: android.app.Activity, savedInstanceState: Bundle?) {}
                override fun onActivityResumed(activity: android.app.Activity) {
                    DiagnosticLogger.updateAppState(WebSocketRuntime.isAppInForeground, activity.javaClass.simpleName)
                }
                override fun onActivityPaused(activity: android.app.Activity) {}
                override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: Bundle) {}
                override fun onActivityDestroyed(activity: android.app.Activity) {}
            }
        )
    }

    private fun kickStreamThumbnailHeaders(): Map<String, String> {
        val cookies = linkedSetOf<String>()
        fun collectCookies(url: String) {
            runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
                ?.split(';')
                ?.map { it.trim() }
                ?.filter { it.isNotBlank() }
                ?.forEach(cookies::add)
        }
        collectCookies("https://kick.com")
        collectCookies("https://stream.kick.com")
        val cookieHeader = cookies.joinToString("; ")
        val sessionToken = AuthStateHelper.extractKickSessionToken(cookieHeader)
        val authCookie = cookies.firstOrNull { it.startsWith("auth-token=", ignoreCase = true) }
            ?.substringAfter('=', "")
            ?.takeIf { it.isNotBlank() }
        return buildMap {
            put("Referer", "https://kick.com/")
            put("Origin", "https://kick.com")
            put("User-Agent", "Mozilla/5.0 (Android) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/145.0.0.0 Mobile Safari/537.36")
            if (cookies.isNotEmpty()) {
                put("Cookie", cookieHeader)
            }
            sessionToken?.let { put("Authorization", "Bearer $it") }
                ?: authCookie?.let { put("Authorization", "Bearer $it") }
                ?: AuthStateHelper.getKickBearerToken(this@XtraApp)?.let { put("Authorization", it) }
        }
    }

    private val kickCdnHeaders: Map<String, String> by lazy {
        mapOf(
            "Referer" to "https://kick.com/",
            "User-Agent" to "Mozilla/5.0 (Android) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/145.0.0.0 Mobile Safari/537.36",
        )
    }

    private fun kickImageHeaders(url: String): Map<String, String>? {
        return when (classifyKickImageUrl(url)) {
            KickImageHostTier.AUTHENTICATED_THUMBNAIL -> kickStreamThumbnailHeaders()
            KickImageHostTier.PUBLIC_CDN -> kickCdnHeaders
            null -> null
        }
    }

    @OptIn(ExperimentalCoilApi::class)
    override fun newImageLoader(context: PlatformContext): ImageLoader {
        return ImageLoader.Builder(context).apply {
            diskCache {
                DiskCache.Builder()
                    .directory(context.cacheDir.resolve("image_cache"))
                    .build()
            }
            if (BuildConfig.DEBUG) {
                logger(DebugLogger())
            }
            if (com.github.andreyasadchy.xtra.ui.view.TvUi.isTv(this@XtraApp)) {
                memoryCache {
                    coil3.memory.MemoryCache.Builder()
                        .maxSizePercent(context, 0.22)
                        .build()
                }
            }
            components {
                add(SvgDecoder.Factory())
                // fallback preview interceptor when stream thumbnails fail
                add(com.github.andreyasadchy.xtra.ui.tv.TvThumbnails.PreviewInterceptor { xtraModule.okHttpClient.value })
                val networkLibrary = prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP)
                when {
                    networkLibrary == C.HTTP_ENGINE && xtraModule.httpEngine.value != null -> @SuppressLint("NewApi") {
                        add(NetworkFetcher.Factory(
                            networkClient = {
                                object : NetworkClient {
                                    override suspend fun <T> executeRequest(request: NetworkRequest, block: suspend (NetworkResponse) -> T): T {
                                        val requestBody = request.body?.let {
                                            val buffer = Buffer()
                                            it.writeTo(buffer)
                                            buffer.readByteArray()
                                        }
                                        val requestMillis = System.currentTimeMillis()
                                        val response = suspendCancellableCoroutine { continuation ->
                                            val timeout = NetworkUtils.HttpEngineTimeout()
                                            val request = xtraModule.httpEngine.value!!.newUrlRequestBuilder(
                                                request.url,
                                                xtraModule.cronetExecutor.value,
                                                NetworkUtils.ByteArrayUrlCallback(continuation, timeout)
                                            ).apply {
                                                mergeKickImageHeaders(
                                                    request.headers.asMap(),
                                                    kickImageHeaders(request.url),
                                                ).forEach { (name, value) ->
                                                    addHeader(name, value)
                                                }
                                                requestBody?.let {
                                                    setUploadDataProvider(NetworkUtils.ByteArrayUploadProvider(requestBody), xtraModule.cronetExecutor.value)
                                                }
                                                setHttpMethod(request.method)
                                            }.build()
                                            timeout.start(request, continuation)
                                            request.start()
                                            continuation.invokeOnCancellation {
                                                request.cancel()
                                                timeout.stop()
                                            }
                                        }
                                        val responseMillis = System.currentTimeMillis()
                                        return block(
                                            NetworkResponse(
                                                code = response.info.httpStatusCode,
                                                requestMillis = requestMillis,
                                                responseMillis = responseMillis,
                                                headers = NetworkHeaders.Builder().apply {
                                                    response.info.headers.asList.forEach {
                                                        add(it.key, it.value)
                                                    }
                                                }.build(),
                                                body = response.body.inputStream().source().buffer().let(::NetworkResponseBody),
                                            )
                                        )
                                    }
                                }
                            },
                            cacheStrategy = { CacheControlCacheStrategy() }
                        ))
                    }
                    networkLibrary == C.CRONET && xtraModule.cronetEngine.value != null -> {
                        add(NetworkFetcher.Factory(
                            networkClient = {
                                object : NetworkClient {
                                    override suspend fun <T> executeRequest(request: NetworkRequest, block: suspend (NetworkResponse) -> T): T {
                                        val requestBody = request.body?.let {
                                            val buffer = Buffer()
                                            it.writeTo(buffer)
                                            buffer.readByteArray()
                                        }
                                        val requestMillis = System.currentTimeMillis()
                                        val response = suspendCancellableCoroutine { continuation ->
                                            val timeout = NetworkUtils.CronetTimeout()
                                            val request = xtraModule.cronetEngine.value!!.newUrlRequestBuilder(
                                                request.url,
                                                NetworkUtils.ByteArrayCronetCallback(continuation, timeout),
                                                xtraModule.cronetExecutor.value
                                            ).apply {
                                                mergeKickImageHeaders(
                                                    request.headers.asMap(),
                                                    kickImageHeaders(request.url),
                                                ).forEach { (name, value) ->
                                                    addHeader(name, value)
                                                }
                                                requestBody?.let {
                                                    setUploadDataProvider(UploadDataProviders.create(requestBody), xtraModule.cronetExecutor.value)
                                                }
                                                setHttpMethod(request.method)
                                            }.build()
                                            timeout.start(request, continuation)
                                            request.start()
                                            continuation.invokeOnCancellation {
                                                request.cancel()
                                                timeout.stop()
                                            }
                                        }
                                        val responseMillis = System.currentTimeMillis()
                                        return block(
                                            NetworkResponse(
                                                code = response.info.httpStatusCode,
                                                requestMillis = requestMillis,
                                                responseMillis = responseMillis,
                                                headers = NetworkHeaders.Builder().apply {
                                                    response.info.allHeadersAsList.forEach {
                                                        add(it.key, it.value)
                                                    }
                                                }.build(),
                                                body = response.body.inputStream().source().buffer().let(::NetworkResponseBody),
                                            )
                                        )
                                    }
                                }
                            },
                            cacheStrategy = { CacheControlCacheStrategy() }
                        ))
                    }
                    else -> {
                        val coilClient = xtraModule.okHttpClient.value.newBuilder()
                            .addNetworkInterceptor(Interceptor { chain ->
                                val request = chain.request()
                                val extraHeaders = kickImageHeaders(request.url.toString())
                                if (extraHeaders != null) {
                                    val newReq = request.newBuilder()
                                    extraHeaders.forEach { (name, value) ->
                                        newReq.header(name, value)
                                    }
                                    chain.proceed(newReq.build())
                                } else if (request.header("Cookie") != null || request.header("Authorization") != null) {
                                    chain.proceed(
                                        request.newBuilder()
                                            .removeHeader("Cookie")
                                            .removeHeader("Authorization")
                                            .build()
                                    )
                                } else {
                                    chain.proceed(request)
                                }
                            })
                            .build()
                        val stvClient = coilClient.newBuilder()
                            .dispatcher(StvCdnHealth.DEFAULT.createDispatcher())
                            .connectionPool(ConnectionPool())
                            .protocols(listOf(Protocol.HTTP_1_1))
                            .build()
                        val imageCalls = Call.Factory { request ->
                            val client = if (request.url.host == StvCdnHealth.CDN_HOST) stvClient else coilClient
                            client.newCall(request)
                        }
                        add(OkHttpNetworkFetcherFactory(
                            callFactory = { imageCalls },
                            cacheStrategy = { CacheControlCacheStrategy() }
                        ))
                    }
                }
            }
        }.build()
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE) {
            val aggressive = level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
                level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
            com.github.andreyasadchy.xtra.ui.tv.TvWallpaper.trimMemory(aggressive = aggressive)
            runCatching { com.bumptech.glide.Glide.get(this).trimMemory(level) }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onLowMemory() {
        @Suppress("DEPRECATION")
        super.onLowMemory()
        com.github.andreyasadchy.xtra.ui.tv.TvWallpaper.trimMemory(aggressive = true)
        runCatching { com.bumptech.glide.Glide.get(this).clearMemory() }
    }
}
