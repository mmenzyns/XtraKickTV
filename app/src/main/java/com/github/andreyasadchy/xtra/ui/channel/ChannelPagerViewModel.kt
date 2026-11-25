package com.github.andreyasadchy.xtra.ui.channel

import android.annotation.SuppressLint
import android.net.http.HttpEngine
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.model.NotificationUser
import com.github.andreyasadchy.xtra.model.ShownNotification
import com.github.andreyasadchy.xtra.model.ui.LocalChannelFollow
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.model.ui.User
import com.github.andreyasadchy.xtra.repository.BookmarksRepository
import com.github.andreyasadchy.xtra.repository.KickRepository
import com.github.andreyasadchy.xtra.repository.LocalChannelFollowsRepository
import com.github.andreyasadchy.xtra.repository.NotificationsRepository
import com.github.andreyasadchy.xtra.repository.OfflineVideosRepository
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.NetworkUtils
import com.github.andreyasadchy.xtra.util.NetworkUtils.executeAsync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.OkHttpClient
import okhttp3.Request
import org.chromium.net.CronetEngine
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ExecutorService
import kotlin.time.Instant

class ChannelPagerViewModel(
    private val localChannelFollowsRepository: LocalChannelFollowsRepository,
    private val offlineVideosRepository: OfflineVideosRepository,
    private val bookmarksRepository: BookmarksRepository,
    private val notificationsRepository: NotificationsRepository,
    private val kickRepository: KickRepository,
    private val httpEngine: Lazy<HttpEngine?>,
    private val cronetEngine: Lazy<CronetEngine?>,
    private val cronetExecutor: Lazy<ExecutorService>,
    private val okHttpClient: Lazy<OkHttpClient>,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    val integrity = MutableSharedFlow<String?>()

    private val args = ChannelPagerFragmentArgs.fromSavedStateHandle(savedStateHandle)
    private val _notificationsEnabled = MutableStateFlow<Boolean?>(null)
    val notificationsEnabled: StateFlow<Boolean?> = _notificationsEnabled
    val notifications = MutableStateFlow<Pair<Boolean, String?>?>(null)
    private val _isFollowing = MutableStateFlow<Boolean?>(null)
    val isFollowing: StateFlow<Boolean?> = _isFollowing
    val follow = MutableStateFlow<Pair<Boolean, String?>?>(null)
    private var updatedLocalUser = false

    private val _stream = MutableStateFlow<Stream?>(null)
    val stream: StateFlow<Stream?> = _stream
    private val _user = MutableStateFlow<User?>(null)
    val user: StateFlow<User?> = _user

    fun loadStream(
        networkLibrary: String? = null,
        gqlHeaders: Map<String, String> = emptyMap(),
        helixHeaders: Map<String, String> = emptyMap(),
        enableIntegrity: Boolean = false,
    ) {
        val slug = args.channelLogin?.trim()?.takeIf { it.isNotBlank() } ?: return
        if (_stream.value == null) {
            viewModelScope.launch {
                try {
                    val channel = kickRepository.getChannel(slug, prefetchBadgeCatalog = false)
                    val s = kickRepository.toStream(channel)
                    if (channel.livestream != null) {
                        _stream.value = s
                    }
                    _user.value = User(
                        channelId = channel.id?.toString() ?: args.channelId,
                        channelLogin = channel.slug ?: slug,
                        channelName = channel.user?.username ?: channel.slug ?: slug,
                        profileImageUrl = channel.user?.profileImage,
                        broadcasterType = if (channel.verified == true) "partner" else null,
                        followersCount = channel.followersCount,
                        bannerImageURL = channel.bannerImage?.url,
                        lastBroadcast = channel.livestream?.createdAt,
                        description = channel.user?.bio,
                    )
                } catch (_: Exception) {
                }
            }
        }
    }

    fun enableNotifications(
        userId: String?,
        channelId: String?,
        setting: Int,
        notificationsEnabled: Boolean,
        networkLibrary: String? = null,
        gqlHeaders: Map<String, String> = emptyMap(),
        enableIntegrity: Boolean = false,
    ) {
        viewModelScope.launch {
            try {
                if (!channelId.isNullOrBlank()) {
                    notificationsRepository.saveUser(NotificationUser(channelId))
                    _notificationsEnabled.value = true
                    notifications.value = Pair(true, null)
                    if (notificationsEnabled) {
                        _stream.value?.createdAt.takeUnless { it.isNullOrBlank() }?.let {
                            Instant.parseOrNull(it)?.toEpochMilliseconds()?.takeIf { ms -> ms > 0 }
                        }?.let {
                            notificationsRepository.saveList(listOf(ShownNotification(channelId, it)))
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    fun disableNotifications(
        userId: String?,
        channelId: String?,
        setting: Int,
        networkLibrary: String? = null,
        gqlHeaders: Map<String, String> = emptyMap(),
        enableIntegrity: Boolean = false,
    ) {
        viewModelScope.launch {
            try {
                if (!channelId.isNullOrBlank()) {
                    notificationsRepository.deleteUser(NotificationUser(channelId))
                    _notificationsEnabled.value = false
                    notifications.value = Pair(false, null)
                }
            } catch (_: Exception) {
            }
        }
    }

    fun updateNotifications(
        networkLibrary: String? = null,
        gqlHeaders: Map<String, String> = emptyMap(),
        helixHeaders: Map<String, String> = emptyMap(),
    ) {
        viewModelScope.launch {
            notificationsRepository.getNewStreams(networkLibrary, gqlHeaders, helixHeaders)
        }
    }

    fun isFollowingChannel(
        userId: String?,
        channelId: String?,
        channelLogin: String?,
        setting: Int,
        networkLibrary: String? = null,
        gqlHeaders: Map<String, String> = emptyMap(),
        helixHeaders: Map<String, String> = emptyMap(),
    ) {
        if (_isFollowing.value == null) {
            viewModelScope.launch {
                try {
                    val slug = channelLogin?.trim()?.takeIf { it.isNotBlank() } ?: args.channelLogin
                    val localFollow = localChannelFollowsRepository.getFollow(channelId, slug) != null
                    val remoteFollow = if (setting == 0 && !slug.isNullOrBlank()) {
                        runCatching { kickRepository.getKickAccountFollowState(slug) }.getOrNull()
                    } else null
                    _isFollowing.value = remoteFollow ?: localFollow
                    if (!channelId.isNullOrBlank()) {
                        _notificationsEnabled.value = notificationsRepository.getUserById(channelId) != null
                    }
                } catch (_: Exception) {
                }
            }
        }
    }

    fun saveFollowChannel(
        userId: String?,
        channelId: String?,
        channelLogin: String?,
        channelName: String?,
        setting: Int,
        liveNotificationsEnabled: Boolean,
        disableNotifications: Boolean,
        networkLibrary: String? = null,
        gqlHeaders: Map<String, String> = emptyMap(),
        enableIntegrity: Boolean = false,
    ) {
        viewModelScope.launch {
            try {
                val slug = channelLogin?.trim()?.takeIf { it.isNotBlank() } ?: args.channelLogin
                val resolvedId = channelId?.takeIf { it.isNotBlank() }
                    ?: slug?.let { runCatching { kickRepository.getChannel(it, prefetchBadgeCatalog = false).id?.toString() }.getOrNull() }
                    ?: slug
                if (!resolvedId.isNullOrBlank()) {
                    var mask = C.FOLLOW_SOURCE_MASK_LOCAL
                    if (setting == 0 && !slug.isNullOrBlank()) {
                        val synced = runCatching { kickRepository.setKickAccountFollow(slug, follow = true) }.getOrDefault(false)
                        if (synced) mask = C.FOLLOW_SOURCE_MASK_KICK
                    }
                    localChannelFollowsRepository.save(
                        LocalChannelFollow(
                            userId = resolvedId,
                            userLogin = slug,
                            userName = channelName ?: slug,
                            sourceMask = mask,
                        )
                    )
                    _isFollowing.value = true
                    follow.value = Pair(true, null)
                    if (!disableNotifications) {
                        notificationsRepository.saveUser(NotificationUser(resolvedId))
                        _notificationsEnabled.value = true
                    }
                    if (liveNotificationsEnabled) {
                        _stream.value?.createdAt.takeUnless { it.isNullOrBlank() }?.let {
                            Instant.parseOrNull(it)?.toEpochMilliseconds()?.takeIf { ms -> ms > 0 }
                        }?.let {
                            notificationsRepository.saveList(listOf(ShownNotification(resolvedId, it)))
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    fun deleteFollowChannel(
        userId: String?,
        channelId: String?,
        setting: Int,
        networkLibrary: String? = null,
        gqlHeaders: Map<String, String> = emptyMap(),
        enableIntegrity: Boolean = false,
    ) {
        viewModelScope.launch {
            try {
                val slug = args.channelLogin
                if (setting == 0 && !slug.isNullOrBlank()) {
                    runCatching { kickRepository.setKickAccountFollow(slug, follow = false) }
                }
                localChannelFollowsRepository.getFollow(channelId, slug)?.let {
                    localChannelFollowsRepository.delete(it)
                }
                _isFollowing.value = false
                follow.value = Pair(false, null)
                if (!channelId.isNullOrBlank()) {
                    notificationsRepository.deleteUser(NotificationUser(channelId))
                }
                _notificationsEnabled.value = false
            } catch (_: Exception) {
            }
        }
    }

    fun updateLocalUser(networkLibrary: String?, filesDir: String, user: User) {
        if (!updatedLocalUser) {
            updatedLocalUser = true
            user.id.takeIf { !it.isNullOrBlank() }?.let { userId ->
                viewModelScope.launch {
                    val downloadedLogo = user.profileImage.takeIf { !it.isNullOrBlank() }?.let { url ->
                        File(filesDir, "profile_pics").mkdir()
                        val path = filesDir + File.separator + "profile_pics" + File.separator + userId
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
                                            FileOutputStream(path).use { it.write(response.body) }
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
                                            FileOutputStream(path).use { it.write(response.body) }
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
                            } catch (_: Exception) {
                            }
                        }
                        path
                    }
                    localChannelFollowsRepository.getById(userId)?.let {
                        localChannelFollowsRepository.update(it.apply {
                            userLogin = user.login
                            userName = user.name
                        })
                    }
                    offlineVideosRepository.getByUserId(userId).forEach {
                        offlineVideosRepository.update(it.apply {
                            channelLogin = user.login
                            channelName = user.name
                            channelLogo = downloadedLogo
                        })
                    }
                    bookmarksRepository.getByUserId(userId).forEach {
                        bookmarksRepository.update(it.apply {
                            userLogin = user.login
                            userName = user.name
                            userLogo = downloadedLogo
                        })
                    }
                }
            }
        }
    }

    companion object {
        val ChannelPagerViewModelFactory = viewModelFactory {
            initializer {
                val savedStateHandle = createSavedStateHandle()
                val application = (this[APPLICATION_KEY] as XtraApp)
                val xtraModule = application.xtraModule
                ChannelPagerViewModel(
                    xtraModule.localChannelFollowsRepository,
                    xtraModule.offlineVideosRepository,
                    xtraModule.bookmarksRepository,
                    xtraModule.notificationsRepository,
                    xtraModule.kickRepository,
                    xtraModule.httpEngine,
                    xtraModule.cronetEngine,
                    xtraModule.cronetExecutor,
                    xtraModule.okHttpClient,
                    savedStateHandle,
                )
            }
        }
    }
}
