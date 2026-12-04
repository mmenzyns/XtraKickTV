package com.github.andreyasadchy.xtra.ui.tv.home

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.paging.PagingSource
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.model.kick.ClipsPeriod
import com.github.andreyasadchy.xtra.model.kick.Language
import com.github.andreyasadchy.xtra.model.ui.Clip
import com.github.andreyasadchy.xtra.model.ui.Game
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.model.ui.User
import com.github.andreyasadchy.xtra.model.ui.Video
import com.github.andreyasadchy.xtra.repository.BookmarksRepository
import com.github.andreyasadchy.xtra.repository.FollowedLiveStreamsRepository
import com.github.andreyasadchy.xtra.repository.KickRepository
import com.github.andreyasadchy.xtra.repository.LocalChannelFollowsRepository
import com.github.andreyasadchy.xtra.repository.LocalGameFollowsRepository
import com.github.andreyasadchy.xtra.repository.OfflineVideosRepository
import com.github.andreyasadchy.xtra.repository.datasource.ChannelClipsDataSource
import com.github.andreyasadchy.xtra.repository.datasource.ChannelSuggestionsDataSource
import com.github.andreyasadchy.xtra.repository.datasource.FollowedChannelsDataSource
import com.github.andreyasadchy.xtra.repository.datasource.FollowedGamesDataSource
import com.github.andreyasadchy.xtra.repository.datasource.FollowedStreamsDataSource
import com.github.andreyasadchy.xtra.repository.datasource.FollowedVideosDataSource
import com.github.andreyasadchy.xtra.repository.datasource.GameStreamsDataSource
import com.github.andreyasadchy.xtra.repository.datasource.GamesDataSource
import com.github.andreyasadchy.xtra.repository.datasource.StreamsDataSource
import com.github.andreyasadchy.xtra.ui.tv.TvFavorites
import com.github.andreyasadchy.xtra.ui.tv.TvMultiStreamGroups
import com.github.andreyasadchy.xtra.ui.tv.TvStats
import com.github.andreyasadchy.xtra.util.AuthStateHelper
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class TvHomeMultiStream(
    val group: TvMultiStreamGroups.Group,
    val liveStreams: List<Stream>,
    val totalViewers: Int,
    val sharedGame: String?,
)

/** Rows of the TV home: customizable order, visibility, discovery rows, pinned categories, and per-language rows. */
class TvHomeViewModel(
    private val applicationContext: Context,
    private val localChannelFollowsRepository: LocalChannelFollowsRepository,
    private val localGameFollowsRepository: LocalGameFollowsRepository,
    private val offlineVideosRepository: OfflineVideosRepository,
    private val bookmarksRepository: BookmarksRepository,
    private val kickRepository: KickRepository,
    private val followedLiveStreamsRepository: FollowedLiveStreamsRepository,
) : ViewModel() {

    val followed = MutableStateFlow<List<Stream>?>(null)
    val favorites = MutableStateFlow<List<Stream>?>(null)
    val multiStreams = MutableStateFlow<List<TvHomeMultiStream>>(emptyList())
    /** Latest videos of the followed channels (logged in only: Twitch gives them to the account). */
    val followedVideos = MutableStateFlow<List<Video>?>(null)
    val followedClips = MutableStateFlow<List<Clip>?>(null)
    val popular = MutableStateFlow<List<Stream>?>(null)
    val recommended = MutableStateFlow<List<Stream>?>(null)
    val followedGames = MutableStateFlow<List<Game>?>(null)
    val offlineChannels = MutableStateFlow<List<User>?>(null)
    val recentChannels = MutableStateFlow<List<com.github.andreyasadchy.xtra.ui.tv.TvRecentChannels.ResolvedItem>?>(null)
    val games = MutableStateFlow<List<Game>?>(null)
    /** Rows of the popular streams of one language (`lang:<code>` -> streams). */
    val languageRows = MutableStateFlow<Map<String, List<Stream>>>(emptyMap())
    /** Pinned category stream rows (`cat:...` -> streams). */
    val categoryRows = MutableStateFlow<Map<String, List<Stream>>>(emptyMap())
    /** True while the rows load again, the refresh button turns. */
    val refreshing = MutableStateFlow(false)
    /** Time of the last load: added to the thumbnails, Twitch keeps the same address for a new picture. */
    val stamp = MutableStateFlow(0L)

    private var loadedAt = 0L
    private var loadedActiveIds: List<String>? = null
    private class StreamRowPager(
        val source: PagingSource<Int, Stream>,
        @Volatile var nextKey: Int?,
        @Volatile var loading: Boolean = false,
        @Volatile var emptyAppendPages: Int = 0,
    )

    private var followedSource: PagingSource<Int, Stream>? = null
    private var followedNextKey: Int? = null
    private var loadingMoreFollowed = false
    private var offlineSource: FollowedChannelsDataSource? = null
    private var offlineNextKey: Int? = null
    private var loadingMoreOffline = false
    @Volatile private var popularPager: StreamRowPager? = null
    private val languagePagers = java.util.concurrent.ConcurrentHashMap<String, StreamRowPager>()
    private val categoryPagers = java.util.concurrent.ConcurrentHashMap<String, StreamRowPager>()

    /** Picture of the account logged in, for the greeting at the top of the home. */
    val accountImage = MutableStateFlow<String?>(null)
    private var accountImageOf: String? = null

    private fun loadAccountImage() {
        val login = applicationContext.tokenPrefs().getString(C.KICK_USER_LOGIN, null)?.takeIf { it.isNotBlank() }
        if (login == null) {
            accountImage.value = null
            accountImageOf = null
            return
        }
        if (login == accountImageOf && accountImage.value != null) {
            return
        }
        accountImageOf = login
        viewModelScope.launch {
            // the slug of a channel has "-" where the name of the account has "_"
            val slugs = listOf(login.lowercase(), login.lowercase().replace('_', '-')).distinct()
            for (slug in slugs) {
                try {
                    // profileImage: Kick names the field profile_pic, profilepic, profile_picture or profilePic
                    val image = kickRepository.getChannel(slug, prefetchBadgeCatalog = false).user?.profileImage
                    if (image != null) {
                        accountImage.value = image
                        return@launch
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("KickAccount", "channel $slug could not be read for the picture: ${e.message}")
                }
            }
            android.util.Log.w("KickAccount", "no picture found for the account")
        }
    }

    private fun computeFavorites(list: List<Stream>?): List<Stream>? {
        val source = list ?: return null
        val favOrder = TvFavorites.items.value.mapIndexed { idx, fav -> fav.login.lowercase() to idx }.toMap()
        if (favOrder.isEmpty()) return emptyList()
        return source
            .filter { s -> s.channelLogin?.lowercase() in favOrder }
            .sortedBy { s -> favOrder[s.channelLogin?.lowercase()] ?: Int.MAX_VALUE }
    }

    private fun sortOfflineChannels(list: List<User>): List<User> {
        val favOrder = TvFavorites.items.value.mapIndexed { idx, fav -> fav.login.lowercase() to idx }.toMap()
        return list.sortedWith(
            compareBy<User> { u -> favOrder[u.login?.lowercase()] ?: Int.MAX_VALUE }
                .thenByDescending { it.lastBroadcast ?: "" }
        )
    }

    private fun applyBlacklistToMemory() {
        followed.value?.let { list ->
            val filtered = com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.filterStreams(list)
            followed.value = filtered
            favorites.value = computeFavorites(filtered)
        }
        popular.value?.let { popular.value = com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.filterStreams(it) }
        recommended.value?.let { recommended.value = com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.filterStreams(it) }
        followedGames.value?.let { followedGames.value = com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.filterGames(it) }
        games.value?.let { games.value = com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.filterGames(it) }
        followedVideos.value?.let { list ->
            followedVideos.value = list.filterNot { v ->
                com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isChannelBlocked(v.channelId, v.channelLogin) ||
                    com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isCategoryBlocked(v.gameId, v.gameSlug, v.gameName)
            }
        }
        followedClips.value?.let { list ->
            followedClips.value = list.filterNot { c ->
                com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isChannelBlocked(c.channelId, c.channelLogin) ||
                    com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isCategoryBlocked(c.gameId, c.gameSlug, c.gameName)
            }
        }
        offlineChannels.value?.let { list ->
            offlineChannels.value = list.filterNot { u ->
                com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isChannelBlocked(u.id, u.login)
            }
        }
        recentChannels.value?.let { list ->
            recentChannels.value = list.filterNot { item ->
                com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isChannelBlocked(item.channelId, item.login)
            }
        }
        if (languageRows.value.isNotEmpty()) {
            languageRows.value = languageRows.value.mapValues { (_, list) ->
                com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.filterStreams(list)
            }.filterValues { it.isNotEmpty() }
        }
        if (categoryRows.value.isNotEmpty()) {
            categoryRows.value = categoryRows.value.mapValues { (_, list) ->
                com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.filterStreams(list, ignoreCategory = true)
            }.filterValues { it.isNotEmpty() }
        }
    }

    init {
        TvFavorites.load(applicationContext)
        com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.load(applicationContext)
        // a channel added to the favorites or removed: the followed row and favorites row update at once
        viewModelScope.launch {
            TvFavorites.items.collect {
                followed.value?.let { list ->
                    val sorted = TvFavorites.sort(list.sortedByDescending { stream -> stream.viewerCount })
                    followed.value = sorted
                    favorites.value = computeFavorites(sorted)
                }
                offlineChannels.value?.let { list ->
                    offlineChannels.value = sortOfflineChannels(list)
                }
            }
        }
        viewModelScope.launch {
            var first = true
            var lastTotal = com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.totalCount(applicationContext)
            com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.changes.collect {
                val nowTotal = com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.totalCount(applicationContext)
                if (first) {
                    first = false
                    lastTotal = nowTotal
                } else {
                    val unhidden = nowTotal < lastTotal
                    lastTotal = nowTotal
                    applyBlacklistToMemory()
                    loadedAt = 0L
                    if (unhidden) {
                        load(force = true)
                    }
                }
            }
        }
        viewModelScope.launch {
            var first = true
            TvMultiStreamGroups.changes.collect {
                if (first) {
                    first = false
                } else {
                    refreshMultiStreams()
                }
            }
        }
        viewModelScope.launch {
            var first = true
            com.github.andreyasadchy.xtra.ui.tv.TvRecentChannels.changes.collect {
                if (first) {
                    first = false
                } else {
                    refreshRecentChannels()
                }
            }
        }
        viewModelScope.launch {
            var first = true
            TvHomeRows.changes.collect {
                if (first) {
                    first = false
                } else {
                    load(force = true)
                }
            }
        }
        viewModelScope.launch {
            var seenGen = com.github.andreyasadchy.xtra.ui.tv.TvFollow.gameChanges.value
            com.github.andreyasadchy.xtra.ui.tv.TvFollow.gameChanges.collect { gen ->
                if (gen != seenGen) {
                    seenGen = gen
                    val activeEntries = TvHomeRows.load(applicationContext).filter { it.enabled }
                    if (activeEntries.any { it.id == TvHomeRows.ROW_FOLLOWED_GAMES }) {
                        followedGames.value = com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.filterGames(
                            loadPage(
                                FollowedGamesDataSource(
                                    localFollowsGame = localGameFollowsRepository,
                                    kickRepository = kickRepository,
                                )
                            )
                        )
                    }
                }
            }
        }
    }

    /** Loads the rows, again when they are older than [maxAgeMs]. */
    fun load(force: Boolean = false, maxAgeMs: Long = 60_000L) {
        loadAccountImage()
        val prefs = applicationContext.prefs()
        val activeEntries = TvHomeRows.load(applicationContext).filter { it.enabled }
        val activeIds = activeEntries.map { it.id }
        if (!force && loadedAt != 0L && System.currentTimeMillis() - loadedAt < maxAgeMs &&
            activeIds == loadedActiveIds
        ) {
            return
        }
        loadedActiveIds = activeIds
        loadedAt = System.currentTimeMillis()
        followedSource = null
        followedNextKey = null
        loadingMoreFollowed = false
        offlineSource = null
        offlineNextKey = null
        loadingMoreOffline = false
        val activeSet = activeIds.toSet()
        val showHero = prefs.getBoolean(C.TV_HOME_HERO, true)
        val networkLibrary = prefs.getString(C.NETWORK_LIBRARY, C.OKHTTP)
        val isKickLoggedIn = AuthStateHelper.isKickLoggedIn(applicationContext)
        refreshing.value = true
        val jobs = mutableListOf<Job>()

        val needFollowed = showHero ||
            TvHomeRows.ROW_FOLLOWED in activeSet ||
            TvHomeRows.ROW_FAVORITES in activeSet ||
            TvHomeRows.ROW_FOLLOWED_VIDEOS in activeSet ||
            TvHomeRows.ROW_RECOMMENDED in activeSet ||
            TvHomeRows.ROW_FOLLOWED_CLIPS in activeSet ||
            TvHomeRows.ROW_OFFLINE_CHANNELS in activeSet

        val followedJob: Job? = if (needFollowed) {
            viewModelScope.launch {
                val source = createFollowedSource()
                val page = try {
                    source.load(PagingSource.LoadParams.Refresh(null, 30, false)) as? PagingSource.LoadResult.Page
                } catch (_: Exception) {
                    null
                }
                val list = page?.data.orEmpty().distinctBy { it.channelId ?: it.channelLogin }
                followedSource = source
                followedNextKey = page?.nextKey
                followed.value = list
                favorites.value = computeFavorites(list)
            }.also { jobs += it }
        } else {
            followed.value = emptyList()
            favorites.value = emptyList()
            null
        }

        if (TvHomeRows.ROW_MULTISTREAMS in activeSet) {
            jobs += viewModelScope.launch {
                refreshMultiStreams()
            }
        } else {
            multiStreams.value = emptyList()
        }

        if (showHero || TvHomeRows.ROW_POPULAR in activeSet) {
            jobs += viewModelScope.launch {
                val source = createPopularSource()
                val (items, nextKey) = loadStreamPages(source)
                popularPager = StreamRowPager(source, nextKey)
                popular.value = items
            }
        } else {
            popularPager = null
            popular.value = emptyList()
        }

        if (TvHomeRows.ROW_FOLLOWED_VIDEOS in activeSet && isKickLoggedIn) {
            jobs += viewModelScope.launch {
                followedVideos.value = loadPage(
                    FollowedVideosDataSource(
                        localChannelFollowsRepository = localChannelFollowsRepository,
                        kickRepository = kickRepository,
                    )
                ).filterNot { v ->
                    com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isChannelBlocked(v.channelId, v.channelLogin) ||
                        com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isCategoryBlocked(v.gameId, v.gameSlug, v.gameName)
                }
            }
        } else {
            followedVideos.value = emptyList()
        }

        if (TvHomeRows.ROW_RECOMMENDED in activeSet) {
            jobs += viewModelScope.launch {
                followedJob?.join()
                recommended.value = loadRecommendedStreams(
                    followedStreams = followed.value.orEmpty(),
                    networkLibrary = networkLibrary,
                )
            }
        } else {
            recommended.value = emptyList()
        }

        if (TvHomeRows.ROW_FOLLOWED_CLIPS in activeSet) {
            jobs += viewModelScope.launch {
                followedJob?.join()
                followedClips.value = loadFollowedTopClips(
                    followedStreams = followed.value.orEmpty(),
                )
            }
        } else {
            followedClips.value = emptyList()
        }

        if (TvHomeRows.ROW_FOLLOWED_GAMES in activeSet) {
            jobs += viewModelScope.launch {
                kotlinx.coroutines.delay(250L)
                followedGames.value = com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.filterGames(
                    loadPage(
                        FollowedGamesDataSource(
                            localFollowsGame = localGameFollowsRepository,
                            kickRepository = kickRepository,
                        )
                    )
                )
            }
        } else {
            followedGames.value = emptyList()
        }

        if (TvHomeRows.ROW_OFFLINE_CHANNELS in activeSet) {
            jobs += viewModelScope.launch {
                if (followedJob != null) followedJob.join() else kotlinx.coroutines.delay(250L)
                val liveIds = followed.value.orEmpty().mapNotNull { it.channelId }.toSet()
                val liveLogins = followed.value.orEmpty().mapNotNull { it.channelLogin?.lowercase() }.toSet()
                val source = FollowedChannelsDataSource(
                    sort = "last_broadcast",
                    order = "desc",
                    localFollowsChannel = localChannelFollowsRepository,
                    kickRepository = kickRepository,
                    avatarScope = viewModelScope,
                )
                val page = try {
                    source.load(PagingSource.LoadParams.Refresh(null, 100, false)) as? PagingSource.LoadResult.Page
                } catch (_: Exception) {
                    null
                }
                offlineSource = source
                offlineNextKey = page?.nextKey
                val offline = page?.data.orEmpty()
                    .filter { u ->
                        u.liveViewers == null &&
                            (u.id == null || u.id !in liveIds) &&
                            (u.login.let { l -> l == null || l.lowercase() !in liveLogins }) &&
                            !com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isChannelBlocked(u.id, u.login)
                    }
                    .distinctBy { it.id ?: it.login }
                offlineChannels.value = sortOfflineChannels(offline)
            }
        } else {
            offlineChannels.value = emptyList()
        }

        val languages = activeEntries.mapNotNull { TvHomeRows.parseLanguage(it.id) }.distinct()
        if (languages.isNotEmpty()) {
            jobs += viewModelScope.launch {
                kotlinx.coroutines.delay(250L)
                languagePagers.clear()
                languageRows.value = languages.map { language ->
                    async {
                        val source = createLanguageSource(language)
                        val (items, nextKey) = loadStreamPages(source)
                        if (items.isNotEmpty()) {
                            languagePagers[language] = StreamRowPager(source, nextKey)
                        }
                        language to items
                    }
                }.map { it.await() }.filter { it.second.isNotEmpty() }.toMap()
            }
        } else {
            languagePagers.clear()
            languageRows.value = emptyMap()
        }

        val categories = activeEntries.mapNotNull { TvHomeRows.parseCategory(it.id) }
        if (categories.isNotEmpty()) {
            jobs += viewModelScope.launch {
                kotlinx.coroutines.delay(250L)
                categoryPagers.clear()
                categoryRows.value = categories.map { spec ->
                    async {
                        val source = createCategorySource(spec)
                        val (items, nextKey) = loadStreamPages(source)
                        if (items.isNotEmpty()) {
                            categoryPagers[spec.id] = StreamRowPager(source, nextKey)
                        }
                        spec.id to items
                    }
                }.map { it.await() }.filter { it.second.isNotEmpty() }.toMap()
            }
        } else {
            categoryPagers.clear()
            categoryRows.value = emptyMap()
        }

        if (TvHomeRows.ROW_RECENT_CHANNELS in activeSet) {
            jobs += viewModelScope.launch {
                refreshRecentChannels(followedJob)
            }
        } else {
            recentChannels.value = emptyList()
        }

        if (com.github.andreyasadchy.xtra.ui.tv.TvVodHistorySync.isEnabled(applicationContext)) {
            jobs += viewModelScope.launch {
                com.github.andreyasadchy.xtra.ui.tv.TvVodHistorySync.pullFromTwitch(
                    context = applicationContext,
                    xtraModule = (applicationContext as XtraApp).xtraModule,
                    force = force,
                )
            }
        }

        if (TvHomeRows.ROW_GAMES in activeSet) {
            jobs += viewModelScope.launch {
                kotlinx.coroutines.delay(250L)
                games.value = loadPage(
                    GamesDataSource(
                        tags = null,
                        kickRepository = kickRepository,
                        apiPref = listOf(C.KICK),
                    )
                )
            }
        } else {
            games.value = emptyList()
        }

        viewModelScope.launch {
            jobs.forEach { it.join() }
            stamp.value = System.currentTimeMillis() / 1000
            refreshing.value = false
        }
    }

    private suspend fun collectSeedLogins(followedStreams: List<Stream>, maxSeeds: Int): List<String> {
        val seeds = LinkedHashSet<String>()
        TvFavorites.items.value.forEach { fav ->
            if (fav.login.isNotBlank()) seeds.add(fav.login.trim().lowercase())
        }
        runCatching {
            TvStats.detail(applicationContext, 30).streamers.forEach { r ->
                if (r.key.isNotBlank()) seeds.add(r.key.trim().lowercase())
            }
            if (seeds.size < maxSeeds) {
                TvStats.detail(applicationContext, null).streamers.forEach { r ->
                    if (r.key.isNotBlank()) seeds.add(r.key.trim().lowercase())
                }
            }
        }
        followedStreams.forEach { s ->
            s.channelLogin?.takeIf { it.isNotBlank() }?.let { seeds.add(it.trim().lowercase()) }
        }
        if (seeds.size < maxSeeds) {
            runCatching {
                localChannelFollowsRepository.getAll().forEach { local ->
                    local.userLogin?.takeIf { it.isNotBlank() }?.let { seeds.add(it.trim().lowercase()) }
                }
            }
        }
        return seeds.filterNot { com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isChannelBlocked(null, it) }.take(maxSeeds)
    }

    private suspend fun loadRecommendedStreams(
        followedStreams: List<Stream>,
        networkLibrary: String?,
    ): List<Stream> {
        val seeds = buildList {
            runCatching {
                TvStats.detail(applicationContext, 30).streamers.forEach { if (it.key.isNotBlank()) add(it.key.lowercase()) }
                TvStats.detail(applicationContext, null).streamers.forEach { if (it.key.isNotBlank()) add(it.key.lowercase()) }
            }
            TvFavorites.items.value.forEach { if (it.login.isNotBlank()) add(it.login.lowercase()) }
            followedStreams.forEach { it.channelLogin?.takeIf { l -> l.isNotBlank() }?.let { l -> add(l.lowercase()) } }
            if (isEmpty()) {
                runCatching {
                    localChannelFollowsRepository.getAll().forEach { local ->
                        local.userLogin?.takeIf { l -> l.isNotBlank() }?.let { l -> add(l.lowercase()) }
                    }
                }
            }
        }.distinct().filterNot { com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isChannelBlocked(null, it) }.take(2)
        if (seeds.isEmpty()) return emptyList()

        val followedLogins = followedStreams.mapNotNull { it.channelLogin?.lowercase() }.toSet()
        val rawSuggestions = mutableListOf<Stream>()
        for (seed in seeds) {
            val page = loadPage(
                ChannelSuggestionsDataSource(
                    channelLogin = seed,
                    kickWebHeaders = emptyMap(),
                    kickRepository = kickRepository,
                    enableIntegrity = false,
                    networkLibrary = networkLibrary,
                )
            )
            rawSuggestions += page
        }
        val deduped = LinkedHashMap<String, Stream>()
        for (s in rawSuggestions) {
            val login = s.channelLogin?.takeIf { it.isNotBlank() }?.lowercase() ?: continue
            if (login in followedLogins) continue
            if (com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isChannelBlocked(s.channelId, login)) continue
            if (login !in deduped) {
                deduped[login] = s
            }
        }
        if (deduped.isEmpty()) return emptyList()

        return com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.filterStreams(deduped.values.toList())
            .sortedByDescending { it.viewerCount ?: 0 }
    }

    private suspend fun loadFollowedTopClips(
        followedStreams: List<Stream>,
    ): List<Clip> {
        val seeds = collectSeedLogins(followedStreams, maxSeeds = 6)
        if (seeds.isEmpty()) return emptyList()
        val fetched = kotlinx.coroutines.coroutineScope {
            seeds.map { login ->
                async {
                    loadPage(
                        ChannelClipsDataSource(
                            channelId = null,
                            channelLogin = login,
                            sort = null,
                            gqlQueryPeriod = ClipsPeriod.LAST_WEEK,
                            gqlPeriod = "LAST_WEEK",
                            startedAt = null,
                            endedAt = null,
                            kickRepository = kickRepository,
                        ),
                        size = 8,
                    )
                }
            }.flatMap { it.await() }
        }
        val seen = HashSet<String>()
        return fetched
            .filter { clip ->
                val key = clip.id ?: clip.thumbnailUrl ?: return@filter false
                !com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isChannelBlocked(clip.channelId, clip.channelLogin) &&
                    !com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isCategoryBlocked(clip.gameId, clip.gameSlug, clip.gameName) &&
                    seen.add(key)
            }
            .sortedByDescending { it.viewCount ?: 0 }
            .take(24)
    }

    private suspend fun refreshMultiStreams() {
        val prefs = applicationContext.prefs()
        val active = TvHomeRows.load(applicationContext).any { it.id == TvHomeRows.ROW_MULTISTREAMS && it.enabled }
        if (!active) {
            multiStreams.value = emptyList()
            return
        }
        val groups = TvMultiStreamGroups.list(applicationContext)
        if (groups.isEmpty()) {
            multiStreams.value = emptyList()
            return
        }
        val allLogins = groups.flatMap { g -> g.streams.mapNotNull { it.channelLogin?.trim()?.lowercase() } }
            .filter { it.isNotEmpty() }
            .distinct()
        if (allLogins.isEmpty()) {
            multiStreams.value = emptyList()
            return
        }
        val liveByLogin = mutableMapOf<String, Stream>()
        try {
            allLogins.forEach { login ->
                runCatching {
                    val ch = kickRepository.getChannel(login, prefetchBadgeCatalog = false)
                    if (ch.livestream != null) {
                        liveByLogin[login.lowercase()] = kickRepository.toStream(ch)
                    }
                }
            }
        } catch (_: Exception) {
            return
        }
        multiStreams.value = groups.mapNotNull { group ->
            val live = group.streams.mapNotNull { s -> s.channelLogin?.trim()?.lowercase()?.let { liveByLogin[it] } }
            if (live.size < 2) return@mapNotNull null
            val totalViewers = live.sumOf { it.viewerCount ?: 0 }
            val sharedGame = live.mapNotNull { it.gameName?.takeIf { g -> g.isNotBlank() } }.distinct().singleOrNull()
            TvHomeMultiStream(
                group = group,
                liveStreams = live,
                totalViewers = totalViewers,
                sharedGame = sharedGame,
            )
        }
    }

    fun refreshRecentChannelsNow() {
        viewModelScope.launch {
            refreshRecentChannels()
        }
    }

    private suspend fun refreshRecentChannels(followedJobToWait: Job? = null) {
        val active = TvHomeRows.load(applicationContext).any { it.id == TvHomeRows.ROW_RECENT_CHANNELS && it.enabled }
        if (!active) {
            recentChannels.value = emptyList()
            return
        }
        val entries = com.github.andreyasadchy.xtra.ui.tv.TvRecentChannels.list(applicationContext)
        if (entries.isEmpty()) {
            recentChannels.value = emptyList()
            return
        }
        val prefs = applicationContext.prefs()
        val unfollowedOnly = com.github.andreyasadchy.xtra.ui.tv.TvRecentChannels.filterMode(applicationContext) ==
            com.github.andreyasadchy.xtra.ui.tv.TvRecentChannels.FILTER_UNFOLLOWED

        val liveByLogin = mutableMapOf<String, Stream>()
        val metaUpdates = mutableMapOf<String, Triple<String?, String?, String?>>()
        runCatching {
            val logins = entries.map { it.login }.distinct()
            logins.forEach { login ->
                runCatching {
                    val ch = kickRepository.getChannel(login, prefetchBadgeCatalog = false)
                    val lower = login.lowercase()
                    metaUpdates[lower] = Triple(ch.id?.toString(), ch.user?.username ?: login, ch.user?.profileImage)
                    if (ch.livestream != null) {
                        liveByLogin[lower] = kickRepository.toStream(ch)
                    }
                }
            }
        }
        if (metaUpdates.isNotEmpty()) {
            com.github.andreyasadchy.xtra.ui.tv.TvRecentChannels.updateMetadataIfPresent(applicationContext, metaUpdates)
        }

        val followedSet = if (unfollowedOnly) {
            val set = HashSet<String>()
            followedJobToWait?.join()
            followed.value.orEmpty().forEach { s ->
                s.channelLogin?.lowercase()?.let { set.add(it) }
            }
            runCatching {
                localChannelFollowsRepository.getAll().forEach { local ->
                    local.userLogin?.lowercase()?.let { set.add(it) }
                }
            }
            set
        } else {
            emptySet()
        }

        val refreshedEntries = com.github.andreyasadchy.xtra.ui.tv.TvRecentChannels.list(applicationContext)
        recentChannels.value = refreshedEntries.mapNotNull { entry ->
            val lower = entry.login.lowercase()
            if (unfollowedOnly && lower in followedSet) return@mapNotNull null
            val live = liveByLogin[lower]
            if (live != null && com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isCategoryBlocked(live.gameId, live.gameSlug, live.gameName)) {
                return@mapNotNull null
            }
            com.github.andreyasadchy.xtra.ui.tv.TvRecentChannels.ResolvedItem(
                entry = entry,
                liveStream = live,
            )
        }
    }

    /** Source of the "Followed live" row, also used by the player to load the list again (the other streams, left / right). */
    fun createFollowedSource(): PagingSource<Int, Stream> {
        return FollowedStreamsDataSource(
            followedLiveStreamsRepository = followedLiveStreamsRepository,
        )
    }

    /** Source of the "Popular" row, also used by the player to load the list again (the other streams, left / right). */
    fun createPopularSource(): PagingSource<Int, Stream> {
        val prefs = applicationContext.prefs()
        // languages of the "Popular" row, chosen in the settings (all when none)
        val languages = prefs.getStringSet(C.TV_HOME_LANGUAGES, null)?.filter { it.isNotBlank() }?.ifEmpty { null }
        return StreamsDataSource(
            gqlSort = "VIEWER_COUNT",
            tags = emptyArray(),
            languages = languages?.toTypedArray() ?: emptyArray(),
            kickRepository = kickRepository,
            apiPref = listOf(C.KICK),
        )
    }

    /** Source of a row of the popular streams of one language. */
    fun createLanguageSource(language: String): PagingSource<Int, Stream> {
        return StreamsDataSource(
            gqlSort = "VIEWER_COUNT",
            tags = emptyArray(),
            languages = arrayOf(language),
            kickRepository = kickRepository,
            apiPref = listOf(C.KICK),
        )
    }

    /** Source of a pinned category stream row (`cat:<gameId>:<langMode>:<slug>:<name>`). */
    fun createCategorySource(spec: TvHomeRows.CategorySpec): PagingSource<Int, Stream> {
        val prefs = applicationContext.prefs()
        val languages = if (spec.langMode == TvHomeRows.LANG_MODE_PREF) {
            prefs.getStringSet(C.TV_HOME_LANGUAGES, null)?.filter { it.isNotBlank() }?.ifEmpty { null }
        } else {
            null
        }
        return GameStreamsDataSource(
            gameId = spec.gameId,
            gameSlug = spec.slug.ifBlank { null },
            gameName = spec.name,
            gqlQueryLanguages = languages?.mapNotNull { language -> Language.entries.find { it.rawValue == language } },
            gqlLanguages = languages,
            gqlSort = "VIEWER_COUNT",
            tags = null,
            kickRepository = kickRepository,
            apiPref = listOf(C.KICK),
        )
    }

    fun loadMoreFollowed() {
        if (!applicationContext.prefs().getBoolean(C.TV_HOME_FOLLOWED_SHOW_ALL, false)) return
        val key = followedNextKey ?: return
        val source = followedSource ?: return
        if (loadingMoreFollowed) return
        loadingMoreFollowed = true
        viewModelScope.launch {
            try {
                val page = source.load(PagingSource.LoadParams.Append(key, 30, false)) as? PagingSource.LoadResult.Page
                followedNextKey = page?.nextKey
                val more = page?.data.orEmpty()
                if (more.isNotEmpty()) {
                    val merged = (followed.value.orEmpty() + more)
                        .distinctBy { it.channelId ?: it.channelLogin }
                        .sortedByDescending { it.viewerCount }
                        .let { TvFavorites.sort(it) }
                    followed.value = merged
                    favorites.value = computeFavorites(merged)
                }
            } catch (_: Exception) {
            } finally {
                loadingMoreFollowed = false
            }
        }
    }

    fun loadMorePopular() {
        if (!applicationContext.prefs().getBoolean(C.TV_HOME_FOLLOWED_SHOW_ALL, false)) return
        val pager = popularPager ?: return
        if (pager.nextKey == null || pager.loading) return
        pager.loading = true
        viewModelScope.launch {
            try {
                val merged = appendStreamPage(pager, popular.value.orEmpty())
                if (merged != null && popularPager === pager) {
                    popular.value = merged
                }
            } finally {
                pager.loading = false
            }
        }
    }

    fun loadMoreLanguage(language: String) {
        if (!applicationContext.prefs().getBoolean(C.TV_HOME_FOLLOWED_SHOW_ALL, false)) return
        val pager = languagePagers[language] ?: return
        if (pager.nextKey == null || pager.loading) return
        pager.loading = true
        viewModelScope.launch {
            try {
                val current = languageRows.value[language].orEmpty()
                val merged = appendStreamPage(pager, current)
                if (merged != null && languagePagers[language] === pager) {
                    val updated = LinkedHashMap(languageRows.value)
                    updated[language] = merged
                    languageRows.value = updated
                }
            } finally {
                pager.loading = false
            }
        }
    }

    fun loadMoreCategory(categoryId: String) {
        if (!applicationContext.prefs().getBoolean(C.TV_HOME_FOLLOWED_SHOW_ALL, false)) return
        val pager = categoryPagers[categoryId] ?: return
        if (pager.nextKey == null || pager.loading) return
        pager.loading = true
        viewModelScope.launch {
            try {
                val current = categoryRows.value[categoryId].orEmpty()
                val merged = appendStreamPage(pager, current)
                if (merged != null && categoryPagers[categoryId] === pager) {
                    val updated = LinkedHashMap(categoryRows.value)
                    updated[categoryId] = merged
                    categoryRows.value = updated
                }
            } finally {
                pager.loading = false
            }
        }
    }

    private suspend fun appendStreamPage(
        pager: StreamRowPager,
        existing: List<Stream>,
        pageSize: Int = 30,
    ): List<Stream>? {
        if (existing.size >= MAX_ROW_STREAMS) {
            pager.nextKey = null
            return null
        }
        val key = pager.nextKey ?: return null
        val page = try {
            pager.source.load(PagingSource.LoadParams.Append(key, pageSize, false)) as? PagingSource.LoadResult.Page
        } catch (_: Exception) {
            null
        }
        if (page == null) {
            return null
        }
        pager.nextKey = page.nextKey
        val filtered = page.data.filterNot { s ->
            com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isChannelBlocked(s.channelId, s.channelLogin) ||
                com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isCategoryBlocked(s.gameId, s.gameSlug, s.gameName)
        }
        val merged = mergeUniqueStreams(existing, filtered, MAX_ROW_STREAMS)
        if (merged.size <= existing.size) {
            pager.emptyAppendPages++
            if (page.data.isEmpty() || pager.emptyAppendPages >= 2) {
                pager.nextKey = null
            }
            return null
        }
        pager.emptyAppendPages = 0
        if (merged.size >= MAX_ROW_STREAMS) {
            pager.nextKey = null
        }
        return merged
    }

    fun loadMoreOfflineChannels() {
        val key = offlineNextKey ?: return
        val source = offlineSource ?: return
        if (loadingMoreOffline) return
        loadingMoreOffline = true
        viewModelScope.launch {
            try {
                val page = source.load(PagingSource.LoadParams.Append(key, 100, false)) as? PagingSource.LoadResult.Page
                offlineNextKey = page?.nextKey
                val liveIds = followed.value.orEmpty().mapNotNull { it.channelId }.toSet()
                val liveLogins = followed.value.orEmpty().mapNotNull { it.channelLogin?.lowercase() }.toSet()
                val more = page?.data.orEmpty().filter { u ->
                    u.liveViewers == null &&
                        (u.id == null || u.id !in liveIds) &&
                        (u.login.let { l -> l == null || l.lowercase() !in liveLogins })
                }
                if (more.isNotEmpty()) {
                    val merged = (offlineChannels.value.orEmpty() + more).distinctBy { it.id ?: it.login }
                    offlineChannels.value = sortOfflineChannels(merged)
                }
            } catch (_: Exception) {
            } finally {
                loadingMoreOffline = false
            }
        }
    }

    private suspend fun <K : Any, T : Any> loadPage(source: PagingSource<K, T>, size: Int = 30): List<T> {
        return try {
            (source.load(PagingSource.LoadParams.Refresh(null, size, false)) as? PagingSource.LoadResult.Page)?.data ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private suspend fun loadStreamPages(
        source: PagingSource<Int, Stream>,
        targetCount: Int = 30,
    ): Pair<List<Stream>, Int?> {
        val collected = ArrayList<Stream>(targetCount)
        val seen = HashSet<String>()
        var nextKey: Int? = null
        var first = true
        var pages = 0
        while (collected.size < targetCount && pages < 4) {
            pages++
            val params: PagingSource.LoadParams<Int> = if (first) {
                first = false
                PagingSource.LoadParams.Refresh(null, targetCount, false)
            } else {
                val key = nextKey ?: break
                PagingSource.LoadParams.Append(key, targetCount, false)
            }
            val page = try {
                source.load(params) as? PagingSource.LoadResult.Page
            } catch (_: Exception) {
                null
            } ?: break
            nextKey = page.nextKey
            if (page.data.isEmpty()) {
                nextKey = null
                break
            }
            for (stream in page.data) {
                val idKey = streamUniqueKey(stream) ?: continue
                if (seen.add(idKey)) {
                    collected.add(stream)
                    if (collected.size >= targetCount) break
                }
            }
            if (nextKey == null) break
        }
        return collected to nextKey
    }

    companion object {
        internal const val MAX_ROW_STREAMS = 300

        internal fun streamUniqueKey(stream: Stream): String? =
            (stream.channelId ?: stream.channelLogin)?.lowercase()?.takeIf { it.isNotBlank() }

        /** Appends unique streams from [incoming] onto [existing], preserving order and capping at [maxItems]. */
        internal fun mergeUniqueStreams(
            existing: List<Stream>,
            incoming: List<Stream>,
            maxItems: Int = MAX_ROW_STREAMS,
        ): List<Stream> {
            if (incoming.isEmpty() || existing.size >= maxItems) return existing
            val seen = HashSet<String>(existing.size + incoming.size)
            for (s in existing) {
                streamUniqueKey(s)?.let { seen.add(it) }
            }
            val out = ArrayList<Stream>(minOf(existing.size + incoming.size, maxItems))
            out.addAll(existing)
            for (s in incoming) {
                if (out.size >= maxItems) break
                val key = streamUniqueKey(s) ?: continue
                if (seen.add(key)) {
                    out.add(s)
                }
            }
            return out
        }

        val TvHomeViewModelFactory = viewModelFactory {
            initializer {
                val application = (this[APPLICATION_KEY] as XtraApp)
                val xtraModule = application.xtraModule
                TvHomeViewModel(
                    application.applicationContext,
                    xtraModule.localChannelFollowsRepository,
                    xtraModule.localGameFollowsRepository,
                    xtraModule.offlineVideosRepository,
                    xtraModule.bookmarksRepository,
                    xtraModule.kickRepository,
                    xtraModule.followedLiveStreamsRepository,
                )
            }
        }
    }
}
