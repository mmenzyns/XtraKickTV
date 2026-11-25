package com.github.andreyasadchy.xtra.ui.download

import android.annotation.SuppressLint
import android.content.Context
import android.net.http.HttpEngine
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.model.VideoQuality
import com.github.andreyasadchy.xtra.repository.PlayerRepository
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.NetworkUtils
import com.github.andreyasadchy.xtra.util.NetworkUtils.executeAsync
import com.github.andreyasadchy.xtra.util.m3u8.PlaylistUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.chromium.net.CronetEngine
import java.util.concurrent.ExecutorService

class DownloadViewModel(
    private val applicationContext: Context,
    private val httpEngine: Lazy<HttpEngine?>,
    private val cronetEngine: Lazy<CronetEngine?>,
    private val cronetExecutor: Lazy<ExecutorService>,
    private val okHttpClient: Lazy<OkHttpClient>,
    private val playerRepository: PlayerRepository,
) : ViewModel() {

    val integrity = MutableSharedFlow<String?>()

    private val _qualities = MutableStateFlow<List<VideoQuality>?>(null)
    val qualities: StateFlow<List<VideoQuality>?> = _qualities
    val dismiss = MutableStateFlow(false)
    var backupQualities: List<String>? = null
    var selectedQuality: String? = null

    private fun parseKickQualities(playlist: String, masterUrl: String): List<VideoQuality> {
        val variants = PlaylistUtils.parseVariantUrls(playlist, masterUrl)
        val stableVariantIds = Regex("STABLE-VARIANT-ID=\"(.+?)\"").findAll(playlist).mapNotNull { it.groups[1]?.value }.toList()
        val resolutions = Regex("RESOLUTION=(\\d+x\\d+)").findAll(playlist).mapNotNull { it.groups[1]?.value }.toList()
        val frameRates = Regex("FRAME-RATE=([\\d.]+)\\b").findAll(playlist).mapNotNull { it.groups[1]?.value?.toFloatOrNull() }.toList()
        val bitrates = Regex("BANDWIDTH=(\\d+)\\b").findAll(playlist).mapNotNull { it.groups[1]?.value?.toIntOrNull() }.toList()
        val codecs = Regex("CODECS=\"(.+?)\"").findAll(playlist).mapNotNull { it.groups[1]?.value }.toList()

        val parsed = if (variants.isNotEmpty()) {
            variants.entries.mapIndexed { idx, (variant, url) ->
                val height = variant.first.substringBefore("p", "").takeWhile { it.isDigit() }.toIntOrNull()
                    ?: resolutions.getOrNull(idx)?.substringAfter('x')?.toIntOrNull()
                val fps = variant.first.substringAfter("p", "").takeWhile { it.isDigit() }.toFloatOrNull()
                    ?: frameRates.getOrNull(idx)
                VideoQuality(
                    name = variant.first,
                    resolution = height,
                    frameRate = fps,
                    bitrate = bitrates.getOrNull(idx),
                    codecs = variant.second ?: codecs.getOrNull(idx),
                    url = url,
                )
            }
        } else {
            val urls = Regex("https?://[^\\s]+\\.m3u8[^\\s]*").findAll(playlist).map(MatchResult::value).toList()
            stableVariantIds.mapIndexedNotNull { index, variantId ->
                urls.getOrNull(index)?.let { url ->
                    if (!variantId.endsWith("-portrait")) {
                        VideoQuality(variantId, resolutions.getOrNull(index)?.substringAfter('x')?.toIntOrNull(), frameRates.getOrNull(index), bitrates.getOrNull(index), codecs.getOrNull(index), url)
                    } else null
                }
            }
        }
        return parsed
            .sortedByDescending { it.bitrate }
            .sortedByDescending { it.frameRate }
            .sortedByDescending { it.resolution }
            .toMutableList().apply {
                find { it.name.equals("source", true) }?.let { source ->
                    remove(source)
                    add(0, VideoQuality(VideoQuality.SOURCE_QUALITY, source.resolution, source.frameRate, source.bitrate, source.codecs, source.url))
                }
                find { it.name?.startsWith("audio", true) == true }?.let { audio ->
                    remove(audio)
                    add(VideoQuality(VideoQuality.AUDIO_ONLY_QUALITY, audio.resolution, audio.frameRate, audio.bitrate, audio.codecs, audio.url))
                }
            }
    }

    private suspend fun fetchPlaylistText(networkLibrary: String?, url: String?): String? = withContext(Dispatchers.IO) {
        if (url.isNullOrBlank()) return@withContext null
        playerRepository.loadTextFromUrl(networkLibrary, url) ?: when {
            networkLibrary == C.HTTP_ENGINE && httpEngine.value != null -> @SuppressLint("NewApi") {
                val response = suspendCancellableCoroutine { continuation ->
                    val timeout = NetworkUtils.HttpEngineTimeout()
                    val request = httpEngine.value!!.newUrlRequestBuilder(
                        url,
                        cronetExecutor.value,
                        NetworkUtils.ByteArrayUrlCallback(continuation, timeout)
                    ).build()
                    timeout.start(request, continuation)
                    request.start()
                    continuation.invokeOnCancellation {
                        request.cancel()
                        timeout.stop()
                    }
                }
                if (response.info.httpStatusCode in 200..299) response.body.decodeToString() else null
            }
            networkLibrary == C.CRONET && cronetEngine.value != null -> {
                val response = suspendCancellableCoroutine { continuation ->
                    val timeout = NetworkUtils.CronetTimeout()
                    val request = cronetEngine.value!!.newUrlRequestBuilder(
                        url,
                        NetworkUtils.ByteArrayCronetCallback(continuation, timeout),
                        cronetExecutor.value
                    ).build()
                    timeout.start(request, continuation)
                    request.start()
                    continuation.invokeOnCancellation {
                        request.cancel()
                        timeout.stop()
                    }
                }
                if (response.info.httpStatusCode in 200..299) response.body.decodeToString() else null
            }
            else -> {
                okHttpClient.value.newCall(Request.Builder().url(url).build()).executeAsync().use { response ->
                    if (response.isSuccessful) response.body.string() else null
                }
            }
        }
    }

    fun setStream(
        networkLibrary: String?,
        gqlHeaders: Map<String, String> = emptyMap(),
        channelLogin: String?,
        qualities: List<VideoQuality>?,
        platform: String? = null,
        playerType: String? = null,
        supportedCodecs: String? = null,
        enableIntegrity: Boolean = false,
    ) {
        if (_qualities.value != null) return
        if (!qualities.isNullOrEmpty()) {
            _qualities.value = qualities
            return
        }
        viewModelScope.launch {
            val default = listOf("source", "1080p60", "1080p30", "720p60", "720p30", "480p30", "360p30", "160p30", "audio_only")
            try {
                val list = if (!channelLogin.isNullOrBlank()) {
                    val url = playerRepository.loadStreamPlaylistUrl(channelLogin = channelLogin, forceRefresh = true)
                    val playlist = fetchPlaylistText(networkLibrary, url)
                    if (!playlist.isNullOrBlank()) {
                        parseKickQualities(playlist, url!!)
                    } else if (!url.isNullOrBlank()) {
                        listOf(VideoQuality(VideoQuality.SOURCE_QUALITY, null, null, null, null, url))
                    } else {
                        default.map { VideoQuality(it, url = "") }
                    }
                } else {
                    default.map { VideoQuality(it, url = "") }
                }
                _qualities.value = list
            } catch (_: Exception) {
                _qualities.value = default.map { VideoQuality(it, url = "") }
            }
        }
    }

    fun setVideo(
        networkLibrary: String?,
        gqlHeaders: Map<String, String> = emptyMap(),
        videoId: String?,
        animatedPreviewUrl: String?,
        videoType: String?,
        qualities: List<VideoQuality>?,
        supportedCodecs: String? = null,
        enableIntegrity: Boolean = false,
    ) {
        if (_qualities.value != null) return
        if (!qualities.isNullOrEmpty()) {
            _qualities.value = qualities
            return
        }
        viewModelScope.launch {
            try {
                val result = playerRepository.loadVideoPlaylistUrl(videoId = videoId)
                val url = result.first
                backupQualities = result.second
                val playlist = fetchPlaylistText(networkLibrary, url)
                if (!playlist.isNullOrBlank() && !url.isNullOrBlank()) {
                    val parsed = parseKickQualities(playlist, url)
                    _qualities.value = parsed.ifEmpty {
                        listOf(VideoQuality(VideoQuality.SOURCE_QUALITY, null, null, null, null, url))
                    }
                } else if (!url.isNullOrBlank()) {
                    _qualities.value = listOf(VideoQuality(VideoQuality.SOURCE_QUALITY, null, null, null, null, url))
                } else {
                    dismiss.value = true
                }
            } catch (_: Exception) {
                dismiss.value = true
            }
        }
    }

    fun setClip(
        networkLibrary: String?,
        gqlHeaders: Map<String, String> = emptyMap(),
        clipId: String?,
        qualities: List<VideoQuality>?,
        supportedCodecs: String? = null,
        enableIntegrity: Boolean = false,
    ) {
        if (_qualities.value != null) return
        if (!qualities.isNullOrEmpty()) {
            _qualities.value = qualities
            return
        }
        viewModelScope.launch {
            try {
                val list = playerRepository.loadClipQualities(networkLibrary, gqlHeaders, clipId, supportedCodecs, enableIntegrity)
                if (list != null) {
                    _qualities.value = list
                        .sortedByDescending { it.bitrate }
                        .sortedByDescending { it.frameRate }
                        .sortedByDescending { it.resolution }
                }
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        val DownloadViewModelFactory = viewModelFactory {
            initializer {
                val application = (this[APPLICATION_KEY] as XtraApp)
                val xtraModule = application.xtraModule
                DownloadViewModel(
                    application.applicationContext,
                    xtraModule.httpEngine,
                    xtraModule.cronetEngine,
                    xtraModule.cronetExecutor,
                    xtraModule.okHttpClient,
                    xtraModule.playerRepository,
                )
            }
        }
    }
}
