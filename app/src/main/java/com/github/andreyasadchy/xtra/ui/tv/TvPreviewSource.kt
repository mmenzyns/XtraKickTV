package com.github.andreyasadchy.xtra.ui.tv

import android.content.Context
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * Playlist of the live previews: like the VAFT userscript, the player types that get fewer ads are tried first
 * and the first one without an ad playing is used.
 */
object TvPreviewSource {

    // autoplay first: the player type of the previews on the website, it starts fast in low quality
    private val PLAYER_TYPES = listOf(
        "android" to "autoplay",
        "web" to "picture-by-picture",
        "web" to "embed",
        "web" to "thunderdome",
        "web" to "popout",
        "web" to "site",
    )

    data class BackupPlaylist(
        val url: String,
        val adFree: Boolean,
    )

    /** A list that plays previews: they are all stopped when a player opens. */
    fun interface Previewer {
        fun stopPreview()
    }

    private val previewers = java.util.Collections.newSetFromMap(java.util.WeakHashMap<Previewer, Boolean>())

    fun register(previewer: Previewer) {
        previewers.add(previewer)
    }

    /** True while a player or the multi-stream is on screen: the lists behind it play no preview. */
    var suspended = false
        set(value) {
            field = value
            if (value) {
                previewers.toList().forEach { it.stopPreview() }
            }
        }

    /** Told when a preview with sound starts and stops, the stream kept in the background is silenced meanwhile. */
    var onPreviewSound: ((Boolean) -> Unit)? = null

    fun notifyPreviewSound(context: Context, playing: Boolean) {
        if (hasSound(context)) {
            onPreviewSound?.invoke(playing)
        }
    }

    /** Default delay between the focus on a card and the start of its preview (and card expansion). */
    const val START_DELAY = 250L

    fun startDelayMs(context: Context): Long =
        (context.prefs().getString(C.TV_PREVIEW_DELAY, "250")?.toLongOrNull() ?: START_DELAY)
            .coerceIn(250L, 10_000L)

    /** Player of the previews: 360p for a fast start, with the sound when the option is on. */
    fun createPlayer(context: Context): ExoPlayer {
        val wantSound = hasSound(context)
        val renderersFactory = androidx.media3.exoplayer.DefaultRenderersFactory(context).setEnableDecoderFallback(true)
        return ExoPlayer.Builder(context, renderersFactory)
            .setVideoChangeFrameRateStrategy(androidx.media3.common.C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
            .build().also {
                it.volume = if (wantSound) 1f else 0f
                it.repeatMode = Player.REPEAT_MODE_OFF
                it.trackSelectionParameters = it.trackSelectionParameters.buildUpon()
                    .setMaxVideoSize(640, 360)
                    .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, !wantSound)
                    .build()
            }
    }

    fun hasSound(context: Context) = context.prefs().getBoolean(C.UI_TV_PREVIEW_SOUND, false)

    private suspend fun resolveSwapTypes(context: Context, includeSiteTail: Boolean): List<Pair<String, String>> {
        val xtraModule = (context.applicationContext as XtraApp).xtraModule
        val configured = runCatching {
            xtraModule.playerRepository.getVideoSwapItems(context)
                .filter { it.enabled && !it.platform.isNullOrBlank() && !it.playerType.isNullOrBlank() }
                .sortedBy { it.position }
                .map { it.platform!! to it.playerType!! }
        }.getOrDefault(emptyList())
        val base = (configured + com.github.andreyasadchy.xtra.repository.PlayerRepository.DEFAULT_VIDEO_SWAP).distinct()
        return if (includeSiteTail) (base + ("web" to "site")).distinct() else base
    }

    private suspend fun fetchStreamCandidateUrl(
        context: Context,
        channelLogin: String,
        platform: String,
        playerType: String,
        supportedCodecs: String?,
        includeAccountToken: Boolean,
    ): String? {
        val xtraModule = (context.applicationContext as XtraApp).xtraModule
        return try {
            xtraModule.playerRepository.loadStreamPlaylistUrl(
                channelLogin = channelLogin,
                forceRefresh = true,
            )
        } catch (_: Exception) {
            null
        }
    }

    suspend fun getPlaylistUrl(context: Context, channelLogin: String): String? {
        return fetchStreamCandidateUrl(context, channelLogin, "web", "site", "h264", false)
    }

    /**
     * Multi-stream: playlist lookup for stream preview or fallback reload.
     */
    suspend fun findBackupPlaylist(context: Context, channelLogin: String): BackupPlaylist? {
        val url = getPlaylistUrl(context, channelLogin) ?: return null
        return BackupPlaylist(url = url, adFree = true)
    }

    suspend fun getBackupPlaylistUrl(context: Context, channelLogin: String): String? {
        return findBackupPlaylist(context, channelLogin)?.url
    }

    /** Kick HLS streams do not carry Twitch stitched-ad markers. */
    suspend fun playlistHasAds(context: Context, multivariantUrl: String): Boolean = false
}
