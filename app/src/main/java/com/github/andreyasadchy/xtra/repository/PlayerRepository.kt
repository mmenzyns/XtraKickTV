package com.github.andreyasadchy.xtra.repository

import kotlinx.coroutines.CancellationException
import android.util.Log
import android.annotation.SuppressLint
import android.content.Context
import android.net.http.HttpEngine
import android.os.Build
import android.os.ext.SdkExtensions
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.db.CustomProxiesDao
import com.github.andreyasadchy.xtra.db.PlaybackStatesDao
import com.github.andreyasadchy.xtra.db.RecentEmotesDao
import com.github.andreyasadchy.xtra.db.StreamProxiesDao
import com.github.andreyasadchy.xtra.db.TranslatedChannelsDao
import com.github.andreyasadchy.xtra.db.VideoPositionsDao
import com.github.andreyasadchy.xtra.db.VideoSwapDao
import com.github.andreyasadchy.xtra.model.PlaybackState
import com.github.andreyasadchy.xtra.model.VideoPosition
import com.github.andreyasadchy.xtra.model.VideoQuality
import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.model.chat.RecentEmote
import com.github.andreyasadchy.xtra.model.misc.StvChannelResponse
import com.github.andreyasadchy.xtra.model.misc.StvGlobalResponse
import com.github.andreyasadchy.xtra.model.misc.StvResponse
import com.github.andreyasadchy.xtra.model.ui.CustomProxy
import com.github.andreyasadchy.xtra.model.ui.StreamProxy
import com.github.andreyasadchy.xtra.model.ui.TranslatedChannel
import com.github.andreyasadchy.xtra.model.ui.Video
import com.github.andreyasadchy.xtra.model.ui.VideoSwap
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.HttpEngineUtils
import com.github.andreyasadchy.xtra.util.NetworkUtils
import com.github.andreyasadchy.xtra.util.NetworkUtils.useCancellable
import com.github.andreyasadchy.xtra.util.getByteArrayCronetCallback
import com.github.andreyasadchy.xtra.util.prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.chromium.net.CronetEngine
import org.chromium.net.apihelpers.UploadDataProviders
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterOutputStream

class PlayerRepository(
    private val context: Context,
    private val httpEngine: Lazy<HttpEngine?>,
    private val cronetEngine: Lazy<CronetEngine?>,
    private val cronetExecutor: Lazy<ExecutorService>,
    private val okHttpClient: Lazy<OkHttpClient>,
    private val json: Json,
    private val kickRepository: KickRepository,
    private val recentEmotes: RecentEmotesDao,
    private val translatedChannelsDao: TranslatedChannelsDao,
    private val customProxiesDao: CustomProxiesDao,
    private val streamProxiesDao: StreamProxiesDao,
    private val videoSwapDao: VideoSwapDao,
    private val videoPositions: VideoPositionsDao,
    private val playbackStatesDao: PlaybackStatesDao,
) {

    val resolutionChangeFlow = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val qualityChangeFlow = MutableSharedFlow<String>(extraBufferCapacity = 1)

    suspend fun loadStreamPlaylistUrl(
        channelLogin: String,
        channelId: String? = null,
        forceRefresh: Boolean = true,
    ): String = withContext(Dispatchers.IO) {
        val slug = channelLogin.trim().ifBlank { channelId?.trim().orEmpty() }
        kickRepository.getPlaybackUrl(slug, forceRefresh = forceRefresh)
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException("Kick stream playback URL unavailable for $slug")
    }

    /** Overload kept for TV player/service callers. */
    @Suppress("UNUSED_PARAMETER")
    suspend fun loadStreamPlaylistUrl(
        context: Context,
        networkLibrary: String?,
        gqlHeaders: Map<String, String>,
        channelLogin: String,
        platform: String?,
        playerType: String?,
        supportedCodecs: String?,
        proxyPlaybackAccessToken: Boolean,
        proxyHost: String?,
        proxyPort: Int?,
        proxyUser: String?,
        proxyPassword: String?,
        proxyTimeout: Int?,
        enableIntegrity: Boolean,
    ): String = loadStreamPlaylistUrl(channelLogin = channelLogin)

    suspend fun loadVideoDetails(
        videoId: String?,
        channelSlugOrId: String? = null,
        channelId: String? = null,
    ): Video? = withContext(Dispatchers.IO) {
        val id = videoId?.trim()?.takeIf { it.isNotBlank() } ?: return@withContext null
        kickRepository.getVideoById(id, channelSlugOrId = channelSlugOrId, channelId = channelId)
    }

    suspend fun loadVideoPlaylistUrl(
        videoId: String?,
        channelSlugOrId: String? = null,
        channelId: String? = null,
    ): Pair<String, List<String>> = withContext(Dispatchers.IO) {
        val id = videoId?.trim()?.takeIf { it.isNotBlank() } ?: throw IOException("Missing Kick videoId")
        // The list of the videos of a channel gives numeric ids, that no "video by id" address of Kick knows
        // (404 / 400): those videos are only found, with their address, in that list again. Same fallback as Xtra-Kick.
        suspend fun fromChannelList(): Video? {
            val login = channelSlugOrId?.trim()?.takeIf { it.isNotBlank() && !it.all(Char::isDigit) } ?: return null
            return try {
                kickRepository.getChannelVideos(channelSlug = login, channelId = channelId, limit = 100)
                    .firstOrNull { it.id == id || it.uuid == id || it.slug == id || it.vodId == id }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("KickVodPlayer", "videos of $login could not be read: ${e.message}")
                null
            }
        }

        suspend fun byId(): Video? = kickRepository.getVideoById(id, channelSlugOrId = channelSlugOrId, channelId = channelId)

        val numericId = id.all(Char::isDigit)
        val listed = if (numericId) fromChannelList() ?: byId() else byId() ?: fromChannelList()
        // Kick's public listing APIs no longer return VOD playback URLs (source is empty),
        // so resolve through Kick's own tv.kick.com stream-playback endpoint, matching the
        // recording by its channel id + title/duration.
        val directUrl = listed?.url?.takeIf { it.isNotBlank() }
            ?: (listed?.channelId ?: channelId)?.takeIf { it.isNotBlank() }?.let { chId ->
                kickRepository.resolveVodPlaybackUrlViaStreamApi(
                    channelId = chId,
                    title = listed?.title.orEmpty(),
                    durationSeconds = listed?.durationSeconds?.toLong(),
                )
            }
            ?: kickRepository.resolveSubOnlyVodPlaybackUrl(
                videoId = id,
                channelId = channelId ?: listed?.channelId,
                channelLogin = channelSlugOrId ?: listed?.channelLogin,
                listedVideo = listed,
            )
            ?: throw IOException("Kick video playback URL unavailable for $id (channel $channelSlugOrId, found in lists: ${listed != null})")
        Log.i("KickVodPlayer", "videoId=$id channel=$channelSlugOrId resolved url=$directUrl")
        directUrl to listOf("source", "1080p60", "720p60", "480p30", "360p30", "160p30")
    }

    /** Overload kept for TV player/service callers. */
    @Suppress("UNUSED_PARAMETER")
    suspend fun loadVideoPlaylistUrl(
        networkLibrary: String?,
        gqlHeaders: Map<String, String>,
        videoId: String?,
        supportedCodecs: String?,
        enableIntegrity: Boolean,
        channelSlugOrId: String? = null,
        channelId: String? = null,
    ): Pair<String, List<String>> = loadVideoPlaylistUrl(
        videoId = videoId,
        channelSlugOrId = channelSlugOrId,
        channelId = channelId,
    )

    @Suppress("UNUSED_PARAMETER")
    suspend fun loadClipQualities(
        networkLibrary: String?,
        gqlHeaders: Map<String, String>,
        clipId: String?,
        supportedCodecs: String?,
        enableIntegrity: Boolean,
    ): List<VideoQuality>? = withContext(Dispatchers.IO) {
        val id = clipId?.trim()?.takeIf { it.isNotBlank() } ?: return@withContext null
        val playback = kickRepository.getClipPlayback(id) ?: return@withContext null
        buildList {
            playback.qualities.forEach { quality ->
                val res = quality.name.substringBefore("p").takeWhile { it.isDigit() }.toIntOrNull()
                val fps = quality.name.substringAfter("p", "").takeWhile { it.isDigit() }.toFloatOrNull()
                add(
                    VideoQuality(
                        name = quality.name,
                        resolution = res,
                        frameRate = fps,
                        bitrate = quality.bitrate?.takeIf { it > 0 },
                        codecs = quality.codec,
                        url = quality.url,
                    )
                )
            }
            playback.sourceUrl?.takeIf { it.isNotBlank() }?.let { src ->
                if (none { it.name.equals("source", ignoreCase = true) }) {
                    add(
                        0,
                        VideoQuality(
                            name = "source",
                            resolution = 1080,
                            frameRate = 60f,
                            bitrate = Int.MAX_VALUE,
                            codecs = null,
                            url = src,
                        )
                    )
                }
            }
        }.takeIf { it.isNotEmpty() }
    }

    suspend fun downloadTo(
        networkLibrary: String?,
        url: String,
        output: OutputStream,
        progressListener: NetworkUtils.ProgressListener? = null,
    ) = withContext(Dispatchers.IO) {
        var bytesRead = 0
        val progress = NetworkUtils.ProgressListener {
            bytesRead = it
            progressListener?.update(it)
        }
        val http = NetworkUtils.resolveHttpEngine(networkLibrary, httpEngine)
        val cronet = NetworkUtils.resolveCronetEngine(networkLibrary, cronetEngine)
        val status = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 7 &&
                http is HttpEngine -> {
                val response = NetworkUtils.awaitDownloadRequest { continuation, touch ->
                    val trackedProgress = NetworkUtils.ProgressListener {
                        touch()
                        progress.update(it)
                    }
                    val request = http.newUrlRequestBuilder(
                        url, cronetExecutor.value, HttpEngineUtils.byteArrayUrlCallback(continuation, trackedProgress, output)
                    ).build()
                    request.start()
                    return@awaitDownloadRequest { request.cancel() }
                }
                response.first.httpStatusCode
            }
            cronet != null -> {
                val response = NetworkUtils.awaitDownloadRequest { continuation, touch ->
                    val trackedProgress = NetworkUtils.ProgressListener {
                        touch()
                        progress.update(it)
                    }
                    val request = cronet.newUrlRequestBuilder(
                        url, NetworkUtils.ByteArrayCronetUrlCallback(continuation, trackedProgress, output), cronetExecutor.value
                    ).build()
                    request.start()
                    return@awaitDownloadRequest { request.cancel() }
                }
                response.first.httpStatusCode
            }
            else -> okHttpClient.value.newCall(Request.Builder().url(url).build()).useCancellable { response ->
                if (response.isSuccessful) {
                    response.body.byteStream().use { input ->
                        val buffer = ByteArray(32 * 1024)
                        var count = input.read(buffer)
                        while (count != -1) {
                            output.write(buffer, 0, count)
                            progress.update(Math.addExact(bytesRead, count))
                            count = input.read(buffer)
                        }
                    }
                }
                response.code
            }
        }
        if (status !in 200..299 || bytesRead == 0) throw IOException("Update download failed: HTTP $status, $bytesRead bytes")
    }

    suspend fun loadTextFromUrl(networkLibrary: String?, url: String, headers: Map<String, String> = emptyMap()): String? = withContext(Dispatchers.IO) {
        val http = NetworkUtils.resolveHttpEngine(networkLibrary, httpEngine)
        val cronet = NetworkUtils.resolveCronetEngine(networkLibrary, cronetEngine)
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 7 &&
                http is HttpEngine -> {
                val response = withTimeout(20_000L) {
                    suspendCancellableCoroutine { continuation ->
                        val request = http.newUrlRequestBuilder(url, cronetExecutor.value, HttpEngineUtils.byteArrayUrlCallback(continuation)).apply {
                            headers.forEach { (name, value) -> addHeader(name, value) }
                        }.build()
                        continuation.invokeOnCancellation { request.cancel() }
                        request.start()
                    }
                }
                if (response.first.httpStatusCode in 200..299) {
                    String(response.second)
                } else null
            }
            cronet != null -> {
                val response = withTimeout(20_000L) {
                    suspendCancellableCoroutine { continuation ->
                        val request = cronet.newUrlRequestBuilder(url, getByteArrayCronetCallback(continuation), cronetExecutor.value).apply {
                            headers.forEach { (name, value) -> addHeader(name, value) }
                        }.build()
                        continuation.invokeOnCancellation { request.cancel() }
                        request.start()
                    }
                }
                String(response.second).takeIf { response.first.httpStatusCode in 200..299 }
            }
            else -> {
                okHttpClient.value.newCall(Request.Builder().url(url).apply {
                    headers.forEach { (name, value) -> header(name, value) }
                }.build()).useCancellable { response ->
                    if (response.isSuccessful) {
                        response.body.string()
                    } else null
                }
            }
        }
    }

    @Suppress("UNUSED_PARAMETER")
    suspend fun loadClipUrls(networkLibrary: String?, kickWebHeaders: Map<String, String>, clipId: String?, enableIntegrity: Boolean): Map<Pair<String, String?>, String>? = withContext(Dispatchers.IO) {
        val id = clipId?.takeIf { it.isNotBlank() } ?: return@withContext null
        kickRepository.getClipPlayback(id)?.let { playback ->
            val map = linkedMapOf<Pair<String, String?>, String>()
            playback.sourceUrl?.let { map[Pair("source", null)] = it }
            playback.qualities.forEach { quality ->
                map.putIfAbsent(Pair(quality.name, quality.codec), quality.url)
            }
            map.takeIf { it.isNotEmpty() }
        }
    }

    private fun readCachedEmoteResponse(name: String): String? = try {
        val bytes = FileInputStream(File(File(context.cacheDir, "emote_responses"), name)).use { it.readBytes() }
        val decompressed = ByteArrayOutputStream()
        InflaterOutputStream(decompressed).use { it.write(bytes) }
        decompressed.toByteArray().decodeToString()
    } catch (_: Exception) {
        null
    }

    private fun writeCachedEmoteResponse(name: String, response: String) {
        try {
            val directory = File(context.cacheDir, "emote_responses")
            directory.mkdirs()
            val compressed = ByteArrayOutputStream()
            DeflaterOutputStream(compressed).use { it.write(response.encodeToByteArray()) }
            File(directory, name).writeBytes(compressed.toByteArray())
        } catch (_: Exception) {
        }
    }

    private val stvResponseMemoryCache = ConcurrentHashMap<String, Pair<Long, String>>()
    private val STV_GLOBAL_CACHE_TTL_MS = 6L * 60 * 60 * 1000
    private val STV_EMOTE_SET_CACHE_TTL_MS = 60L * 60 * 1000
    private val STV_LOOKUP_CACHE_TTL_MS = 10L * 60 * 1000
    private val STV_CACHE_MAX_ENTRIES = 32
    private val stvFetchMutexes = Array(32) { Mutex() }

    fun clearStvMemoryCache() {
        stvResponseMemoryCache.clear()
    }

    private suspend fun stvGetCached(
        networkLibrary: String?,
        cacheKey: String,
        ttlMs: Long,
        diskCacheName: String? = null,
        fetch: suspend () -> String? = { stvGet(networkLibrary, cacheKey) },
    ): String? {
        val now = System.currentTimeMillis()
        stvResponseMemoryCache[cacheKey]?.let { (fetchedAtMs, body) ->
            if (now - fetchedAtMs <= ttlMs) return body
        }
        val fetched = stvFetchMutexes[(cacheKey.hashCode() and Int.MAX_VALUE) % stvFetchMutexes.size].withLock {
            stvResponseMemoryCache[cacheKey]?.let { (fetchedAtMs, body) ->
                if (System.currentTimeMillis() - fetchedAtMs <= ttlMs) return@withLock body
            }
            val body = fetch()
            if (body != null && body.trimStart().startsWith("{")) {
                synchronized(stvResponseMemoryCache) {
                    stvResponseMemoryCache[cacheKey] = System.currentTimeMillis() to body
                    while (stvResponseMemoryCache.size > STV_CACHE_MAX_ENTRIES) {
                        stvResponseMemoryCache.entries.minByOrNull { it.value.first }
                            ?.let { stvResponseMemoryCache.remove(it.key) }
                    }
                }
            }
            body
        }
        if (fetched != null) return fetched
        return diskCacheName?.let { readCachedEmoteResponse(it) }
    }

    suspend fun loadGlobalStvEmotes(networkLibrary: String?, useWebp: Boolean): List<Emote> = withContext(Dispatchers.IO) {
        val response = try {
            withTimeout(20_000) {
                val body = stvGetCached(networkLibrary, "https://7tv.io/v3/emote-sets/global", STV_GLOBAL_CACHE_TTL_MS, "global.stv") ?: return@withTimeout null
                json.decodeFromString<StvGlobalResponse>(body).also { decoded ->
                    if (decoded.emotes.isNotEmpty()) {
                        writeCachedEmoteResponse("global.stv", json.encodeToString(StvGlobalResponse.serializer(), decoded))
                    }
                }
            }
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            readCachedGlobalStvSet()
        }
        response?.let { parseStvEmotes(it.emotes, useWebp, Emote.GLOBAL_STV) } ?: emptyList()
    }

    suspend fun loadCachedGlobalStvEmotes(useWebp: Boolean): List<Emote> = withContext(Dispatchers.IO) {
        val set = readCachedGlobalStvSet() ?: return@withContext emptyList()
        parseStvEmotes(set.emotes, useWebp, Emote.GLOBAL_STV)
    }

    private fun readCachedGlobalStvSet(): StvGlobalResponse? =
        readCachedEmoteResponse("global.stv")?.let { cached ->
            runCatching { json.decodeFromString<StvGlobalResponse>(cached) }.getOrNull()
        }

    suspend fun loadStvEmotes(
        networkLibrary: String?,
        channelId: String,
        useWebp: Boolean,
        preferGraphQl: Boolean = false,
        cacheChannelId: String = channelId,
        useDiskFallback: Boolean = true,
    ): Pair<String?, List<Emote>> = withContext(Dispatchers.IO) {
        val cacheName = "channel_$cacheChannelId.stv"
        val restUrl = "https://7tv.io/v3/users/KICK/$channelId"
        val response = try {
            withTimeout(20_000) {
                val decoded = if (preferGraphQl) {
                    coroutineScope {
                        val graphQl = async {
                            val body = stvGetCached(networkLibrary, "kick-emote-set/$channelId", STV_EMOTE_SET_CACHE_TTL_MS) {
                                withTimeoutOrNull(7_000) { fetchStvKickEmoteSet(channelId) }
                            }
                            decodeStvChannelSet(body)
                        }
                        val rest = async {
                            delay(1_500)
                            decodeStvChannelSet(stvGetCached(networkLibrary, restUrl, STV_EMOTE_SET_CACHE_TTL_MS))
                        }
                        select {
                            graphQl.onAwait { it?.also { rest.cancel() } ?: rest.await() }
                            rest.onAwait { it?.also { graphQl.cancel() } ?: graphQl.await() }
                        }
                    }
                } else {
                    decodeStvChannelSet(stvGetCached(networkLibrary, restUrl, STV_EMOTE_SET_CACHE_TTL_MS))
                } ?: return@withTimeout null
                if (decoded.emoteSet.id != null || decoded.emoteSet.emotes.isNotEmpty()) {
                    writeCachedEmoteResponse(cacheName, json.encodeToString(StvChannelResponse.serializer(), decoded))
                }
                decoded
            }
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            null
        } ?: if (useDiskFallback) readCachedStvChannelSet(cacheChannelId) else null
        val set = response?.emoteSet ?: return@withContext null to emptyList()
        set.id to parseStvEmotes(set.emotes, useWebp, Emote.CHANNEL_STV)
    }

    suspend fun loadCachedStvChannelEmotes(channelId: String, useWebp: Boolean): Pair<String?, List<Emote>>? =
        withContext(Dispatchers.IO) {
            val set = readCachedStvChannelSet(channelId)?.emoteSet ?: return@withContext null
            set.id to parseStvEmotes(set.emotes, useWebp, Emote.CHANNEL_STV)
        }

    private fun readCachedStvChannelSet(channelId: String): StvChannelResponse? =
        decodeStvChannelSet(readCachedEmoteResponse("channel_$channelId.stv"))

    private fun decodeStvChannelSet(body: String?): StvChannelResponse? =
        body?.let { runCatching { json.decodeFromString<StvChannelResponse>(it) }.getOrNull() }

    private suspend fun fetchStvKickEmoteSet(channelId: String): String? {
        val connection = runCatching {
            val data = requestStvGraphQl(
                "{ userByConnection(platform: KICK, id: ${JsonPrimitive(channelId)}) { connections { id platform emote_set_id } } }"
            )
            data?.get("userByConnection")?.jsonObject?.get("connections")?.jsonArray
                ?.firstOrNull {
                    it.jsonObject["platform"]?.jsonPrimitive?.content == "KICK" &&
                        it.jsonObject["id"]?.jsonPrimitive?.content == channelId
                }?.jsonObject
        }.getOrElse {
            currentCoroutineContext().ensureActive()
            return null
        }
        val setId = connection?.get("emote_set_id") as? JsonPrimitive ?: return null
        if (setId is JsonNull) return null
        val data = requestStvGraphQl(
            "{ emoteSet(id: $setId) { id emotes { name flags data { animated host { url files { name format } } } } } }"
        )
        val set = data?.get("emoteSet") as? JsonObject ?: return null
        return buildJsonObject { put("emote_set", set) }.toString()
    }

    suspend fun loadStvChannelStyle(networkLibrary: String?, kickUserId: String?): Pair<String?, String?>? = withContext(Dispatchers.IO) {
        if (kickUserId.isNullOrBlank()) return@withContext null
        val body = stvGetCached(networkLibrary, "https://7tv.io/v3/users/KICK/$kickUserId", STV_LOOKUP_CACHE_TTL_MS) ?: return@withContext null
        runCatching {
            fun JsonObject?.text(key: String): String? =
                (this?.get(key) as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
            val style = json.parseToJsonElement(body).jsonObject["user"]?.jsonObject?.get("style")?.jsonObject
            Pair(style.text("paint_id"), style.text("badge_id"))
        }.getOrNull()?.takeIf { (paintId, badgeId) -> !paintId.isNullOrBlank() || !badgeId.isNullOrBlank() }
    }

    suspend fun loadStvCosmetics(paintIds: List<String>, badgeIds: List<String>): JsonObject? = withContext(Dispatchers.IO) {
        val ids = (paintIds + badgeIds).filter { it.isNotBlank() }.distinct().joinToString(",") { JsonPrimitive(it).toString() }
        if (ids.isEmpty()) return@withContext null
        val query = "{ cosmetics(list: [$ids]) { paints { id name gradients { function angle repeat " +
            "image_url stops { at color } } shadows { x_offset y_offset radius color } } " +
            "badges { id name tooltip host { url files { name format } } } } }"
        requestStvGraphQl(query)?.get("cosmetics") as? JsonObject
    }

    private suspend fun requestStvGraphQl(query: String): JsonObject? =
        try {
            okHttpClient.value.newCall(Request.Builder().apply {
                url("https://7tv.io/v3/gql")
                header("User-Agent", "Xtra/" + BuildConfig.VERSION_NAME)
                post(
                    buildJsonObject { put("query", query) }.toString()
                        .toRequestBody("application/json".toMediaType())
                )
            }.build()).useCancellable { response ->
                if (response.isSuccessful) {
                    json.parseToJsonElement(response.body.string()).jsonObject["data"] as? JsonObject
                } else null
            }
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            null
        }

    private suspend fun stvGet(networkLibrary: String?, url: String): String? {
        return try {
            loadTextFromUrl(networkLibrary, url, mapOf("User-Agent" to "Xtra/" + BuildConfig.VERSION_NAME))
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            null
        }
    }

    private fun parseStvEmotes(response: List<StvResponse>, useWebp: Boolean, source: Int): List<Emote> {
        return response.mapNotNull { emote ->
            emote.name?.takeIf { it.isNotBlank() }?.let { name ->
                emote.data?.let { data ->
                    data.host?.let { host ->
                        host.url?.takeIf { it.isNotBlank() }?.let { template ->
                            val urls = host.files?.mapNotNull { file ->
                                file.name?.takeIf {
                                    it.isNotBlank() &&
                                        if (useWebp) {
                                            file.format == "WEBP"
                                        } else {
                                            file.format == "GIF" || file.format == "PNG"
                                        }
                                }?.let { fileName ->
                                    "https:${template}/${fileName}"
                                }
                            }
                            Emote(
                                name = name,
                                url1x = urls?.getOrNull(0) ?: "https:${template}/1x.webp",
                                url2x = urls?.getOrNull(1) ?: if (urls.isNullOrEmpty()) "https:${template}/2x.webp" else null,
                                url3x = urls?.getOrNull(2) ?: if (urls.isNullOrEmpty()) "https:${template}/3x.webp" else null,
                                url4x = urls?.getOrNull(3) ?: if (urls.isNullOrEmpty()) "https:${template}/4x.webp" else null,
                                format = urls?.getOrNull(0)?.substringAfterLast(".") ?: "webp",
                                isAnimated = data.animated != false,
                                isOverlayEmote = emote.flags == 1,
                                source = source,
                            )
                        }
                    }
                }
            }
        }
    }

    suspend fun getStvUser(networkLibrary: String?, userId: String): String? = withContext(Dispatchers.IO) {
        val response = stvGetCached(networkLibrary, "https://7tv.io/v3/users/KICK/$userId", STV_LOOKUP_CACHE_TTL_MS)
            ?: return@withContext null
        runCatching { JSONObject(response).optJSONObject("user")?.optString("id")?.takeIf { it.isNotBlank() } }.getOrNull()
    }

    suspend fun sendStvPresence(networkLibrary: String?, stvUserId: String, channelId: String, sessionId: String?, self: Boolean) = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("kind", 1)
            put("passive", self)
            put("session_id", if (self) sessionId else "undefined")
            putJsonObject("data") {
                put("platform", "KICK")
                put("id", channelId)
            }
        }.toString()
        val http = NetworkUtils.resolveHttpEngine(networkLibrary, httpEngine)
        val cronet = NetworkUtils.resolveCronetEngine(networkLibrary, cronetEngine)
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 7 &&
                http is HttpEngine -> {
                suspendCancellableCoroutine { continuation ->
                    val request = http.newUrlRequestBuilder("https://7tv.io/v3/users/${stvUserId}/presences", cronetExecutor.value, HttpEngineUtils.byteArrayUrlCallback(continuation)).apply {
                        addHeader("Content-Type", "application/json")
                        addHeader("User-Agent", "Xtra/" + BuildConfig.VERSION_NAME)
                        setUploadDataProvider(HttpEngineUtils.byteArrayUploadProvider(body.toByteArray()), cronetExecutor.value)
                    }.build()
                    continuation.invokeOnCancellation { request.cancel() }
                    request.start()
                }
            }
            cronet != null -> {
                suspendCancellableCoroutine<Pair<org.chromium.net.UrlResponseInfo, ByteArray>> { continuation ->
                    val request = cronet.newUrlRequestBuilder("https://7tv.io/v3/users/${stvUserId}/presences", getByteArrayCronetCallback(continuation), cronetExecutor.value).apply {
                        addHeader("Content-Type", "application/json")
                        addHeader("User-Agent", "Xtra/" + BuildConfig.VERSION_NAME)
                        setUploadDataProvider(UploadDataProviders.create(body.toByteArray()), cronetExecutor.value)
                    }.build()
                    continuation.invokeOnCancellation { request.cancel() }
                    request.start()
                }
            }
            else -> {
                okHttpClient.value.newCall(Request.Builder().apply {
                    url("https://7tv.io/v3/users/${stvUserId}/presences")
                    header("Content-Type", "application/json")
                    header("User-Agent", "Xtra/" + BuildConfig.VERSION_NAME)
                    post(body.toRequestBody())
                }.build()).useCancellable { }
            }
        }
    }

    fun loadRecentEmotesFlow() = recentEmotes.getAllFlow()

    suspend fun loadRecentEmotes(): List<RecentEmote> = withContext(Dispatchers.IO) {
        recentEmotes.getAll()
    }

    suspend fun insertRecentEmotes(emotes: Collection<RecentEmote>) = withContext(Dispatchers.IO) {
        val list = if (emotes.size <= RecentEmote.MAX_SIZE) {
            emotes
        } else {
            emotes.toList().takeLast(RecentEmote.MAX_SIZE)
        }
        recentEmotes.ensureMaxSizeAndInsert(list)
    }

    suspend fun getTranslatedChannel(id: String) = withContext(Dispatchers.IO) {
        translatedChannelsDao.getById(id)
    }

    suspend fun saveTranslatedChannel(item: TranslatedChannel) = withContext(Dispatchers.IO) {
        translatedChannelsDao.insert(item)
    }

    suspend fun deleteTranslatedChannel(item: TranslatedChannel) = withContext(Dispatchers.IO) {
        translatedChannelsDao.delete(item)
    }

    suspend fun getCustomProxies() = withContext(Dispatchers.IO) {
        customProxiesDao.getAll()
    }

    suspend fun saveCustomProxies(items: List<CustomProxy>) = withContext(Dispatchers.IO) {
        customProxiesDao.insertList(items)
    }

    suspend fun updateCustomProxies(items: List<CustomProxy>) = withContext(Dispatchers.IO) {
        customProxiesDao.updateList(items)
    }

    suspend fun saveCustomProxy(item: CustomProxy): Long = withContext(Dispatchers.IO) {
        customProxiesDao.insert(item)
    }

    suspend fun deleteCustomProxy(item: CustomProxy) = withContext(Dispatchers.IO) {
        customProxiesDao.delete(item)
    }

    suspend fun updateCustomProxy(item: CustomProxy) = withContext(Dispatchers.IO) {
        customProxiesDao.update(item)
    }

    suspend fun getStreamProxies() = withContext(Dispatchers.IO) {
        streamProxiesDao.getAll()
    }

    suspend fun saveStreamProxies(items: List<StreamProxy>) = withContext(Dispatchers.IO) {
        streamProxiesDao.insertList(items)
    }

    suspend fun updateStreamProxies(items: List<StreamProxy>) = withContext(Dispatchers.IO) {
        streamProxiesDao.updateList(items)
    }

    suspend fun saveStreamProxy(item: StreamProxy): Long = withContext(Dispatchers.IO) {
        streamProxiesDao.insert(item)
    }

    suspend fun deleteStreamProxy(item: StreamProxy) = withContext(Dispatchers.IO) {
        streamProxiesDao.delete(item)
    }

    suspend fun updateStreamProxy(item: StreamProxy) = withContext(Dispatchers.IO) {
        streamProxiesDao.update(item)
    }

    suspend fun getVideoSwapItems() = withContext(Dispatchers.IO) {
        videoSwapDao.getAll()
    }

    suspend fun getVideoSwapItems(context: Context) = withContext(Dispatchers.IO) {
        val prefs = context.prefs()
        val items = videoSwapDao.getAll()
        var changed = false
        if (!prefs.getBoolean(C.VIDEO_SWAP_DEFAULTS_ENABLED, false)) {
            val missing = DEFAULT_VIDEO_SWAP.filter { (platform, playerType) -> items.none { it.platform == platform && it.playerType == playerType } }
            items.filter { item -> DEFAULT_VIDEO_SWAP.any { it.first == item.platform && it.second == item.playerType } && !item.enabled }.let { disabled ->
                if (disabled.isNotEmpty()) {
                    videoSwapDao.updateList(disabled.onEach { it.enabled = true })
                }
            }
            if (missing.isNotEmpty()) {
                val start = (items.maxOfOrNull { it.position } ?: -1) + 1
                videoSwapDao.insertList(missing.mapIndexed { index, (platform, playerType) -> VideoSwap(platform, playerType, start + index) })
            }
            prefs.edit().putBoolean(C.VIDEO_SWAP_DEFAULTS_ADDED, true).putBoolean(C.VIDEO_SWAP_DEFAULTS_ENABLED, true).apply()
            changed = true
        }
        if (changed) videoSwapDao.getAll() else items
    }

    suspend fun saveVideoSwapItems(items: List<VideoSwap>) = withContext(Dispatchers.IO) {
        videoSwapDao.insertList(items)
    }

    suspend fun updateVideoSwapItems(items: List<VideoSwap>) = withContext(Dispatchers.IO) {
        videoSwapDao.updateList(items)
    }

    suspend fun saveVideoSwap(item: VideoSwap): Long = withContext(Dispatchers.IO) {
        videoSwapDao.insert(item)
    }

    suspend fun deleteVideoSwap(item: VideoSwap) = withContext(Dispatchers.IO) {
        videoSwapDao.delete(item)
    }

    suspend fun updateVideoSwap(item: VideoSwap) = withContext(Dispatchers.IO) {
        videoSwapDao.update(item)
    }

    private val stateMutex = Mutex()

    fun loadVideoPositions() = videoPositions.getAll()

    suspend fun getVideoPosition(id: Long) = stateMutex.withLock {
        withContext(Dispatchers.IO) {
            videoPositions.getById(id)
        }
    }

    suspend fun saveVideoPosition(position: VideoPosition) = stateMutex.withLock {
        withContext(Dispatchers.IO) {
            videoPositions.insert(position)
        }
    }

    suspend fun deleteVideoPositions() = stateMutex.withLock {
        withContext(Dispatchers.IO) {
            videoPositions.deleteAll()
        }
    }

    suspend fun getPlaybackStates() = stateMutex.withLock {
        withContext(Dispatchers.IO) {
            playbackStatesDao.getAll()
        }
    }

    suspend fun savePlaybackStates(items: List<PlaybackState>) = stateMutex.withLock {
        withContext(Dispatchers.IO) {
            playbackStatesDao.replaceItems(items)
        }
    }

    suspend fun deletePlaybackStates() = stateMutex.withLock {
        withContext(Dispatchers.IO) {
            playbackStatesDao.deleteAll()
        }
    }

    companion object {
        val DEFAULT_VIDEO_SWAP = emptyList<Pair<String, String>>()
    }
}
