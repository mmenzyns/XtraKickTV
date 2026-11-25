package com.github.andreyasadchy.xtra.ui.tv

import android.content.Context
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.model.NotificationUser
import com.github.andreyasadchy.xtra.model.ui.LocalChannelFollow
import com.github.andreyasadchy.xtra.model.ui.LocalGameFollow
import com.github.andreyasadchy.xtra.util.AuthStateHelper
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.KickApiHelper
import com.github.andreyasadchy.xtra.util.prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * TV: follow a channel or category from card actions using Kick account when logged in
 * and setting == 0, else local Room follow tables.
 */
object TvFollow {

    private fun useAccount(context: Context): Boolean {
        val setting = context.prefs().getString(C.UI_FOLLOW_BUTTON, "0")?.toIntOrNull() ?: 0
        return setting == 0 && AuthStateHelper.isKickLoggedIn(context)
    }

    fun isEnabled(context: Context) = (context.prefs().getString(C.UI_FOLLOW_BUTTON, "0")?.toIntOrNull() ?: 0) != 2

    suspend fun isFollowing(context: Context, channelId: String): Boolean? {
        val module = (context.applicationContext as XtraApp).xtraModule
        return try {
            module.localChannelFollowsRepository.getById(channelId) != null
        } catch (_: Exception) {
            null
        }
    }

    suspend fun setFollowingWithMessage(
        context: Context,
        channelId: String,
        channelLogin: String?,
        channelName: String?,
        follow: Boolean,
    ): String? {
        val module = (context.applicationContext as XtraApp).xtraModule
        val prefs = context.prefs()
        val slug = channelLogin?.trim()?.takeIf { it.isNotBlank() }
        return try {
            var mask = C.FOLLOW_SOURCE_MASK_LOCAL
            if (useAccount(context) && !slug.isNullOrBlank()) {
                val ok = runCatching { module.kickRepository.setKickAccountFollow(slug, follow) }.getOrDefault(false)
                if (ok) mask = C.FOLLOW_SOURCE_MASK_KICK
            }
            if (follow) {
                module.localChannelFollowsRepository.save(
                    LocalChannelFollow(
                        userId = channelId,
                        userLogin = slug ?: channelLogin,
                        userName = channelName ?: slug,
                        sourceMask = mask,
                    )
                )
                if (prefs.getBoolean(C.UI_ACTIVATE_NOTIFICATIONS_WHEN_FOLLOWING, true)) {
                    module.notificationsRepository.saveUser(NotificationUser(channelId))
                }
            } else {
                module.localChannelFollowsRepository.getFollow(channelId, slug)?.let {
                    module.localChannelFollowsRepository.delete(it)
                }
                module.notificationsRepository.deleteUser(NotificationUser(channelId))
            }
            null
        } catch (_: Exception) {
            context.getString(R.string.tv_follow_failed)
        }
    }

    suspend fun setFollowing(
        context: Context,
        channelId: String,
        channelLogin: String?,
        channelName: String?,
        follow: Boolean,
    ): Boolean = setFollowingWithMessage(context, channelId, channelLogin, channelName, follow) == null

    private val _gameChanges = kotlinx.coroutines.flow.MutableStateFlow(0)
    val gameChanges: kotlinx.coroutines.flow.StateFlow<Int> = _gameChanges

    private suspend fun resolveGameId(context: Context, game: com.github.andreyasadchy.xtra.model.ui.Game): String? {
        val slug = KickApiHelper.resolveEffectiveCategorySlug(game.slug, game.name)
        KickApiHelper.sanitizeGameId(game.id, slug)?.takeIf { it.isNotBlank() }?.let { return it }
        if (!slug.isNullOrBlank()) {
            val module = (context.applicationContext as XtraApp).xtraModule
            val sub = runCatching { module.kickRepository.getSubcategory(slug) }.getOrNull()
            sub?.id?.toString()?.takeIf { it.isNotBlank() }?.let { return it }
            return slug
        }
        return null
    }

    suspend fun isFollowingGame(context: Context, game: com.github.andreyasadchy.xtra.model.ui.Game): Boolean? {
        val slug = KickApiHelper.resolveEffectiveCategorySlug(game.slug, game.name)
        val gameId = resolveGameId(context, game) ?: slug ?: return if (game.accountFollow || game.localFollow) true else null
        val module = (context.applicationContext as XtraApp).xtraModule
        return runCatching {
            module.localGameFollowsRepository.getFollowByIdOrSlug(gameId, slug) != null ||
                module.localGameFollowsRepository.getById(gameId) != null
        }.getOrDefault(game.localFollow)
    }

    suspend fun setFollowingGameWithMessage(
        context: Context,
        game: com.github.andreyasadchy.xtra.model.ui.Game,
        follow: Boolean,
    ): String? {
        val appContext = context.applicationContext
        val module = (appContext as XtraApp).xtraModule
        val slug = KickApiHelper.resolveEffectiveCategorySlug(game.slug, game.name)
        val gameId = resolveGameId(appContext, game) ?: slug
            ?: return appContext.getString(R.string.tv_follow_failed)
        return try {
            if (follow) {
                val existing = module.localGameFollowsRepository.getFollowByIdOrSlug(gameId, slug)
                if (existing == null) {
                    val boxArtDir = java.io.File(appContext.filesDir, "box_art").apply { mkdirs() }
                    val file = java.io.File(boxArtDir, gameId.replace('/', '_'))
                    val remoteUrl = withContext(Dispatchers.IO) {
                        game.boxArtUrl?.takeIf { it.startsWith("http") }
                            ?: slug?.let { s -> runCatching { module.kickRepository.getSubcategory(s)?.banner?.imageUrl }.getOrNull() }
                    }
                    val savedLocalFile = if (!remoteUrl.isNullOrBlank()) {
                        withContext(Dispatchers.IO) {
                            runCatching {
                                module.okHttpClient.value.newCall(
                                    okhttp3.Request.Builder().url(remoteUrl).build()
                                ).execute().use { resp ->
                                    if (resp.isSuccessful) {
                                        java.io.FileOutputStream(file).use { out ->
                                            resp.body.byteStream().use { inp -> inp.copyTo(out) }
                                        }
                                        file.exists() && file.length() > 0L
                                    } else false
                                }
                            }.getOrDefault(false)
                        }
                    } else false
                    val storedArt = when {
                        savedLocalFile -> file.path
                        !remoteUrl.isNullOrBlank() -> remoteUrl
                        else -> null
                    }
                    module.localGameFollowsRepository.saveFollow(
                        LocalGameFollow(
                            gameId = gameId,
                            gameSlug = slug,
                            gameName = game.name,
                            boxArt = storedArt,
                        )
                    )
                }
            } else {
                (module.localGameFollowsRepository.getFollowByIdOrSlug(gameId, slug)
                    ?: module.localGameFollowsRepository.getById(gameId))?.let { existing ->
                    module.localGameFollowsRepository.deleteFollow(existing)
                }
            }
            _gameChanges.value++
            null
        } catch (_: Exception) {
            appContext.getString(R.string.tv_follow_failed)
        }
    }
}
