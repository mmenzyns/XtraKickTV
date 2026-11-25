package com.github.andreyasadchy.xtra.ui.game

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
import com.github.andreyasadchy.xtra.model.ui.Game
import com.github.andreyasadchy.xtra.model.ui.LocalGameFollow
import com.github.andreyasadchy.xtra.repository.KickRepository
import com.github.andreyasadchy.xtra.repository.LocalGameFollowsRepository
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.KickApiHelper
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

class GamePagerViewModel(
    private val kickRepository: KickRepository,
    private val localGameFollowsRepository: LocalGameFollowsRepository,
    private val httpEngine: Lazy<HttpEngine?>,
    private val cronetEngine: Lazy<CronetEngine?>,
    private val cronetExecutor: Lazy<ExecutorService>,
    private val okHttpClient: Lazy<OkHttpClient>,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    val integrity = MutableSharedFlow<String?>()

    private val args = GamePagerFragmentArgs.fromSavedStateHandle(savedStateHandle)
    private val _isFollowing = MutableStateFlow<Boolean?>(null)
    val isFollowing: StateFlow<Boolean?> = _isFollowing
    val follow = MutableStateFlow<Pair<Boolean, String?>?>(null)
    private var updatedLocalGame = false

    private val _game = MutableStateFlow<Game?>(null)
    val game: StateFlow<Game?> = _game

    private suspend fun resolveKickCategory(): Game? {
        val slug = KickApiHelper.resolveEffectiveCategorySlug(args.gameSlug, args.gameName)
        val direct = slug?.let { runCatching { kickRepository.getSubcategory(it) }.getOrNull() }
        if (direct != null) return kickRepository.toGame(direct)
        val query = args.gameName?.trim()?.takeIf { it.isNotBlank() } ?: slug ?: return null
        val matches = runCatching { kickRepository.searchWebsite(query).categories }.getOrDefault(emptyList())
        val match = matches.firstOrNull { !args.gameId.isNullOrBlank() && it.id?.toString() == args.gameId }
            ?: matches.firstOrNull { !args.gameName.isNullOrBlank() && it.name.equals(args.gameName, ignoreCase = true) }
            ?: matches.firstOrNull { slug != null && it.slug.equals(slug, ignoreCase = true) }
            ?: matches.firstOrNull()
        return match?.let { kickRepository.toGame(it) }
    }

    fun loadGame(
        networkLibrary: String? = null,
        gqlHeaders: Map<String, String> = emptyMap(),
        helixHeaders: Map<String, String> = emptyMap(),
        enableIntegrity: Boolean = false,
    ) {
        if (_game.value == null) {
            viewModelScope.launch {
                _game.value = resolveKickCategory()
            }
        }
    }

    fun isFollowingGame(
        gameId: String?,
        setting: Int,
        networkLibrary: String? = null,
        gqlHeaders: Map<String, String> = emptyMap(),
    ) {
        if (_isFollowing.value == null) {
            viewModelScope.launch {
                try {
                    val slug = KickApiHelper.resolveEffectiveCategorySlug(args.gameSlug, args.gameName)
                    if (!gameId.isNullOrBlank() || !slug.isNullOrBlank()) {
                        _isFollowing.value = localGameFollowsRepository.getFollowByIdOrSlug(gameId, slug) != null
                    }
                } catch (_: Exception) {
                }
            }
        }
    }

    fun saveFollowGame(
        gameId: String?,
        gameSlug: String?,
        gameName: String?,
        setting: Int,
        filesDir: String,
        networkLibrary: String? = null,
        gqlHeaders: Map<String, String> = emptyMap(),
        helixHeaders: Map<String, String> = emptyMap(),
        enableIntegrity: Boolean = false,
    ) {
        viewModelScope.launch {
            try {
                val slug = KickApiHelper.resolveEffectiveCategorySlug(gameSlug, gameName)
                val sanitizedId = KickApiHelper.sanitizeGameId(gameId, slug) ?: slug
                if (!sanitizedId.isNullOrBlank()) {
                    File(filesDir, "box_art").mkdir()
                    val path = filesDir + File.separator + "box_art" + File.separator + sanitizedId.replace('/', '_')
                    val resolved = _game.value ?: resolveKickCategory()
                    val boxArtUrl = resolved?.boxArtUrl
                    if (!boxArtUrl.isNullOrBlank()) {
                        downloadFile(boxArtUrl, path, networkLibrary)
                    }
                    localGameFollowsRepository.saveFollow(
                        LocalGameFollow(
                            gameId = sanitizedId,
                            gameSlug = resolved?.gameSlug ?: slug,
                            gameName = resolved?.gameName ?: gameName,
                            boxArt = if (File(path).exists()) path else boxArtUrl,
                        )
                    )
                    _isFollowing.value = true
                    follow.value = Pair(true, null)
                }
            } catch (_: Exception) {
            }
        }
    }

    fun deleteFollowGame(
        gameId: String?,
        setting: Int,
        networkLibrary: String? = null,
        gqlHeaders: Map<String, String> = emptyMap(),
        enableIntegrity: Boolean = false,
    ) {
        viewModelScope.launch {
            try {
                val slug = KickApiHelper.resolveEffectiveCategorySlug(args.gameSlug, args.gameName)
                val existing = localGameFollowsRepository.getFollowByIdOrSlug(gameId, slug)
                    ?: gameId?.let { localGameFollowsRepository.getById(it) }
                existing?.let { localGameFollowsRepository.deleteFollow(it) }
                _isFollowing.value = false
                follow.value = Pair(false, null)
            } catch (_: Exception) {
            }
        }
    }

    fun updateLocalGame(
        filesDir: String,
        gameId: String?,
        gameName: String?,
        networkLibrary: String? = null,
        gqlHeaders: Map<String, String> = emptyMap(),
        helixHeaders: Map<String, String> = emptyMap(),
    ) {
        if (!updatedLocalGame) {
            updatedLocalGame = true
            val slug = KickApiHelper.resolveEffectiveCategorySlug(args.gameSlug, gameName)
            val sanitizedId = KickApiHelper.sanitizeGameId(gameId, slug) ?: slug
            if (!sanitizedId.isNullOrBlank()) {
                viewModelScope.launch {
                    File(filesDir, "box_art").mkdir()
                    val path = filesDir + File.separator + "box_art" + File.separator + sanitizedId.replace('/', '_')
                    val resolved = _game.value ?: resolveKickCategory()
                    val boxArtUrl = resolved?.boxArtUrl
                    if (!boxArtUrl.isNullOrBlank()) {
                        downloadFile(boxArtUrl, path, networkLibrary)
                    }
                    localGameFollowsRepository.getFollowByIdOrSlug(gameId, slug)?.let { existing ->
                        localGameFollowsRepository.updateFollow(
                            existing.apply {
                                this.gameName = resolved?.gameName ?: gameName
                                this.gameSlug = resolved?.gameSlug ?: this.gameSlug ?: slug
                                this.boxArt = if (File(path).exists()) path else boxArtUrl ?: this.boxArt
                            }
                        )
                    }
                }
            }
        }
    }

    private suspend fun downloadFile(url: String, path: String, networkLibrary: String?) {
        kotlinx.coroutines.withContext(Dispatchers.IO) {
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
    }

    companion object {
        val GamePagerViewModelFactory = viewModelFactory {
            initializer {
                val savedStateHandle = createSavedStateHandle()
                val application = (this[APPLICATION_KEY] as XtraApp)
                val xtraModule = application.xtraModule
                GamePagerViewModel(
                    xtraModule.kickRepository,
                    xtraModule.localGameFollowsRepository,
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
