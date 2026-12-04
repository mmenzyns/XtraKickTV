package com.github.andreyasadchy.xtra.ui.player

import android.annotation.SuppressLint
import android.net.http.HttpEngine
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.model.NotificationUser
import com.github.andreyasadchy.xtra.model.ShownNotification
import com.github.andreyasadchy.xtra.model.VideoQuality
import com.github.andreyasadchy.xtra.model.ui.Bookmark
import com.github.andreyasadchy.xtra.model.ui.Game
import com.github.andreyasadchy.xtra.model.ui.LocalChannelFollow
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.model.ui.User
import com.github.andreyasadchy.xtra.repository.BookmarksRepository
import com.github.andreyasadchy.xtra.repository.KickRepository
import com.github.andreyasadchy.xtra.repository.LocalChannelFollowsRepository
import com.github.andreyasadchy.xtra.repository.NotificationsRepository
import com.github.andreyasadchy.xtra.repository.PlayerRepository
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.NetworkUtils
import com.github.andreyasadchy.xtra.util.NetworkUtils.executeAsync
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.encodeToJsonElement
import okhttp3.OkHttpClient
import okhttp3.Request
import org.chromium.net.CronetEngine
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutorService
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class PlayerViewModel(
    private val httpEngine: Lazy<HttpEngine?>,
    private val cronetEngine: Lazy<CronetEngine?>,
    private val cronetExecutor: Lazy<ExecutorService>,
    private val okHttpClient: Lazy<OkHttpClient>,
    private val json: Json,
    private val kickRepository: KickRepository,
    private val playerRepository: PlayerRepository,
    private val bookmarksRepository: BookmarksRepository,
    private val localChannelFollowsRepository: LocalChannelFollowsRepository,
    private val notificationsRepository: NotificationsRepository,
) : ViewModel() {

    val integrity = MutableSharedFlow<String?>()

    val stream = MutableStateFlow<Stream?>(null)
    private var streamUpdateJob: Job? = null
    val unlistedVideoQualities = MutableStateFlow<String?>(null)

    @Suppress("UNUSED_PARAMETER")
    suspend fun findArchiveVideoId(networkLibrary: String?, headers: Map<String, String>, channelId: String?, channelLogin: String?, streamCreatedAt: String?): String? {
        val slug = channelLogin?.trim()?.takeIf { it.isNotBlank() }
            ?: channelId?.trim()?.takeIf { it.isNotBlank() }
            ?: return null
        return runCatching { kickRepository.getLivestreamVodId(slug) }.getOrNull()
    }
    val isBookmarked = MutableStateFlow<Boolean?>(null)
    val gamesList = MutableStateFlow<List<Game>?>(null)
    val mutedSegments = MutableStateFlow<List<Pair<Long, Long>>>(emptyList())
    private var mutedSegmentsVideoId: String? = null
    private var mutedSegmentsLoadedOk: Boolean = false
    private var mutedSegmentsJob: Job? = null
    private val _isFollowing = MutableStateFlow<Boolean?>(null)
    val isFollowing: StateFlow<Boolean?> = _isFollowing
    private val _accountFollowedAtMs = MutableStateFlow<Long?>(null)
    val accountFollowedAtMs: StateFlow<Long?> = _accountFollowedAtMs
    private val _accountFollowKnown = MutableStateFlow(false)
    val accountFollowKnown: StateFlow<Boolean> = _accountFollowKnown
    val follow = MutableStateFlow<Pair<Boolean, String?>?>(null)

    fun deletePlaybackStates() {
        viewModelScope.launch {
            playerRepository.deletePlaybackStates()
        }
    }

    fun loadStreamInfo(channelId: String?, channelLogin: String?, viewerCount: Int?, loop: Boolean, networkLibrary: String?, helixHeaders: Map<String, String>, gqlHeaders: Map<String, String>, enableIntegrity: Boolean) {
        if (loop) {
            if (streamUpdateJob?.isActive != true) {
                streamUpdateJob?.cancel()
                streamUpdateJob = viewModelScope.launch {
                    while (isActive) {
                        try {
                            updateStreamInfo(channelId, channelLogin, networkLibrary, helixHeaders, gqlHeaders, enableIntegrity)
                            delay(5.minutes)
                        } catch (e: Exception) {
                            if (e.message == C.FAILED_INTEGRITY_CHECK) {
                                integrity.emit("stream")
                            }
                            delay(1.minutes)
                        }
                    }
                }
            }
        } else {
            if (viewerCount == null) {
                viewModelScope.launch {
                    try {
                        updateStreamInfo(channelId, channelLogin, networkLibrary, helixHeaders, gqlHeaders, enableIntegrity)
                    } catch (e: Exception) {
                        if (e.message == C.FAILED_INTEGRITY_CHECK) {
                            integrity.emit("stream")
                        }
                    }
                }
            }
        }
    }

    @Suppress("UNUSED_PARAMETER")
    private suspend fun updateStreamInfo(channelId: String?, channelLogin: String?, networkLibrary: String?, helixHeaders: Map<String, String>, gqlHeaders: Map<String, String>, enableIntegrity: Boolean) {
        val slug = channelLogin?.trim()?.takeIf { it.isNotBlank() } ?: channelId?.trim()?.takeIf { it.isNotBlank() } ?: return
        val channel = runCatching { kickRepository.getChannel(slug, prefetchBadgeCatalog = false, forceRefresh = true) }.getOrNull() ?: return
        val live = channel.livestream ?: return
        stream.value = Stream(
            id = live.id?.toString(),
            source = C.KICK,
            channelId = channel.id?.toString() ?: channelId,
            channelLogin = channel.slug ?: channelLogin ?: slug,
            channelName = channel.user?.username ?: channel.slug ?: channelLogin,
            playbackUrl = live.playbackUrl ?: channel.playbackUrl,
            gameId = live.category?.id?.toString(),
            gameSlug = live.category?.slug,
            gameName = live.category?.name,
            title = live.title,
            viewerCount = live.viewerCount,
            startedAt = live.createdAt,
            thumbnailUrl = live.thumbnail?.url,
            profileImageUrl = channel.user?.profileImage,
            tags = live.tags,
        )
    }

    @Suppress("UNUSED_PARAMETER")
    fun findUnlistedVideo(networkLibrary: String?, qualities: List<VideoQuality>?, streamId: String?, channelLogin: String?, streamCreatedAt: String?) {
        unlistedVideoQualities.value = null
    }

    @Suppress("UNUSED_PARAMETER")
    fun loadGamesList(videoId: String?, networkLibrary: String?, gqlHeaders: Map<String, String>, enableIntegrity: Boolean) {
        if (gamesList.value == null) {
            gamesList.value = emptyList()
        }
    }

    @Suppress("UNUSED_PARAMETER")
    fun loadMutedSegments(
        videoId: String?,
        networkLibrary: String?,
        webHeaders: Map<String, String>,
        fallbackHeaders: Map<String, String>,
    ) {
        mutedSegmentsJob?.cancel()
        mutedSegmentsVideoId = videoId
        mutedSegmentsLoadedOk = true
        mutedSegments.value = emptyList()
    }

    fun checkBookmark(id: String) {
        viewModelScope.launch {
            isBookmarked.value = bookmarksRepository.getByVideoId(id) != null
        }
    }

    fun saveBookmark(filesDir: String, networkLibrary: String?, helixHeaders: Map<String, String>, gqlHeaders: Map<String, String>, videoId: String?, title: String?, uploadDate: String?, durationSeconds: Int?, type: String?, animatedPreviewUrl: String?, channelId: String?, channelLogin: String?, channelName: String?, channelImage: String?, thumbnail: String?, gameId: String?, gameSlug: String?, gameName: String?) {
        viewModelScope.launch {
            val item = videoId?.let { bookmarksRepository.getByVideoId(it) }
            if (item != null) {
                bookmarksRepository.delete(item)
            } else {
                val downloadedThumbnail = videoId.takeIf { !it.isNullOrBlank() }?.let { id ->
                    thumbnail.takeIf { !it.isNullOrBlank() }?.let { url ->
                        File(filesDir, "thumbnails").mkdir()
                        val path = filesDir + File.separator + "thumbnails" + File.separator + id
                        viewModelScope.launch(Dispatchers.IO) {
                            try {
                                when {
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
                                        if (response.info.httpStatusCode in 200..299) {
                                            FileOutputStream(path).use {
                                                it.write(response.body)
                                            }
                                        }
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
                                        if (response.info.httpStatusCode in 200..299) {
                                            FileOutputStream(path).use {
                                                it.write(response.body)
                                            }
                                        }
                                    }
                                    else -> {
                                        okHttpClient.value.newCall(Request.Builder().url(url).build()).executeAsync().use { response ->
                                            if (response.isSuccessful) {
                                                FileOutputStream(path).use { outputStream ->
                                                    response.body.byteStream().use { inputStream ->
                                                        inputStream.copyTo(outputStream)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            } catch (e: Exception) {

                            }
                        }
                        path
                    }
                }
                val downloadedLogo = channelId.takeIf { !it.isNullOrBlank() }?.let { id ->
                    channelImage.takeIf { !it.isNullOrBlank() }?.let { url ->
                        File(filesDir, "profile_pics").mkdir()
                        val path = filesDir + File.separator + "profile_pics" + File.separator + id
                        viewModelScope.launch(Dispatchers.IO) {
                            try {
                                when {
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
                                        if (response.info.httpStatusCode in 200..299) {
                                            FileOutputStream(path).use {
                                                it.write(response.body)
                                            }
                                        }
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
                                        if (response.info.httpStatusCode in 200..299) {
                                            FileOutputStream(path).use {
                                                it.write(response.body)
                                            }
                                        }
                                    }
                                    else -> {
                                        okHttpClient.value.newCall(Request.Builder().url(url).build()).executeAsync().use { response ->
                                            if (response.isSuccessful) {
                                                FileOutputStream(path).use { outputStream ->
                                                    response.body.byteStream().use { inputStream ->
                                                        inputStream.copyTo(outputStream)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            } catch (e: Exception) {

                            }
                        }
                        path
                    }
                }
                val userTypes = channelId?.let { User(channelId = it) }
                bookmarksRepository.save(
                    Bookmark(
                        videoId = videoId,
                        userId = channelId,
                        userLogin = channelLogin,
                        userName = channelName,
                        userType = userTypes?.type,
                        userBroadcasterType = userTypes?.broadcasterType,
                        userLogo = downloadedLogo,
                        gameId = gameId,
                        gameSlug = gameSlug,
                        gameName = gameName,
                        title = title,
                        createdAt = uploadDate,
                        thumbnail = downloadedThumbnail,
                        type = type,
                        duration = durationSeconds.toString(),
                        animatedPreviewURL = animatedPreviewUrl
                    )
                )
            }
        }
    }

    @Suppress("UNUSED_PARAMETER")
    fun isFollowingChannel(userId: String?, channelId: String?, channelLogin: String?, setting: Int, networkLibrary: String?, gqlHeaders: Map<String, String>, helixHeaders: Map<String, String>) {
        if (_isFollowing.value == null) {
            viewModelScope.launch {
                try {
                    val slug = channelLogin?.trim()?.takeIf { it.isNotBlank() }
                    val id = channelId?.trim()?.takeIf { it.isNotBlank() }
                    if (id != null || slug != null) {
                        val isOwnChannel = !userId.isNullOrBlank() && userId == id
                        if (isOwnChannel) {
                            _accountFollowKnown.value = true
                        }
                        val hasAccount = !gqlHeaders[C.HEADER_TOKEN].isNullOrBlank() || !helixHeaders[C.HEADER_TOKEN].isNullOrBlank() || slug != null
                        val queryAccountFollowMs: suspend () -> Boolean? = {
                            if (slug != null && !isOwnChannel) {
                                runCatching { kickRepository.getKickAccountFollowState(slug) }.getOrNull()
                            } else null
                        }
                        val accountFollows = setting == 0 && !isOwnChannel && hasAccount
                        if (accountFollows) {
                            val following = queryAccountFollowMs()
                            if (following != null) {
                                _accountFollowedAtMs.value = if (following) 1L else null
                                _accountFollowKnown.value = true
                                _isFollowing.value = following
                            } else {
                                _isFollowing.value = id?.let { localChannelFollowsRepository.getById(it) != null } ?: false
                            }
                        } else {
                            _isFollowing.value = id?.let { localChannelFollowsRepository.getById(it) != null } ?: false
                        }
                    }
                } catch (_: Exception) {
                }
            }
        }
    }

    @Suppress("UNUSED_PARAMETER")
    fun saveFollowChannel(userId: String?, channelId: String?, channelLogin: String?, channelName: String?, setting: Int, liveNotificationsEnabled: Boolean, disableNotifications: Boolean, startedAt: String?, networkLibrary: String?, gqlHeaders: Map<String, String>, enableIntegrity: Boolean) {
        viewModelScope.launch {
            try {
                val slug = channelLogin?.trim()?.takeIf { it.isNotBlank() }
                val id = channelId?.trim()?.takeIf { it.isNotBlank() } ?: slug
                if (!id.isNullOrBlank()) {
                    var accountSaved = false
                    var errorMessage: String? = null
                    if (setting == 0 && userId != id && !slug.isNullOrBlank()) {
                        runCatching { kickRepository.setKickAccountFollow(slug, true) }
                            .onSuccess { applied ->
                                accountSaved = applied
                                if (!applied) errorMessage = "Follow rejected"
                            }
                            .onFailure { err -> errorMessage = err.message ?: err.toString() }
                    }
                    if (accountSaved || setting != 0) {
                        localChannelFollowsRepository.save(LocalChannelFollow(id, channelLogin, channelName))
                        _isFollowing.value = true
                        if (accountSaved) {
                            _accountFollowedAtMs.value = System.currentTimeMillis()
                            _accountFollowKnown.value = true
                        }
                        follow.value = Pair(true, null)
                        if (!disableNotifications) {
                            notificationsRepository.saveUser(NotificationUser(id))
                        }
                        if (liveNotificationsEnabled) {
                            startedAt.takeUnless { it.isNullOrBlank() }?.let {
                                Instant.parseOrNull(it)?.toEpochMilliseconds()?.takeIf { ms -> ms > 0 }
                            }?.let {
                                notificationsRepository.saveList(listOf(ShownNotification(id, it)))
                            }
                        }
                    } else if (!errorMessage.isNullOrBlank()) {
                        follow.value = Pair(true, errorMessage)
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    @Suppress("UNUSED_PARAMETER")
    fun deleteFollowChannel(userId: String?, channelId: String?, setting: Int, networkLibrary: String?, gqlHeaders: Map<String, String>, enableIntegrity: Boolean, channelLogin: String? = null) {
        viewModelScope.launch {
            try {
                val id = channelId?.trim()?.takeIf { it.isNotBlank() } ?: return@launch
                val existing = localChannelFollowsRepository.getById(id)
                val slug = channelLogin?.trim()?.takeIf { it.isNotBlank() } ?: existing?.userLogin
                var errorMessage: String? = null
                if (setting == 0 && userId != id && !slug.isNullOrBlank()) {
                    runCatching { kickRepository.setKickAccountFollow(slug, false) }
                        .onFailure { err -> errorMessage = err.message ?: err.toString() }
                }
                if (!errorMessage.isNullOrBlank()) {
                    follow.value = Pair(false, errorMessage)
                } else {
                    existing?.let { localChannelFollowsRepository.delete(it) }
                    _isFollowing.value = false
                    _accountFollowedAtMs.value = null
                    _accountFollowKnown.value = true
                    follow.value = Pair(false, null)
                    notificationsRepository.deleteUser(NotificationUser(id))
                }
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        val PlayerViewModelFactory = viewModelFactory {
            initializer {
                val application = (this[APPLICATION_KEY] as XtraApp)
                val xtraModule = application.xtraModule
                PlayerViewModel(xtraModule.httpEngine, xtraModule.cronetEngine, xtraModule.cronetExecutor, xtraModule.okHttpClient, xtraModule.json, xtraModule.kickRepository, xtraModule.playerRepository, xtraModule.bookmarksRepository, xtraModule.localChannelFollowsRepository, xtraModule.notificationsRepository)
            }
        }
    }
}