package com.github.andreyasadchy.xtra.repository.datasource

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.github.andreyasadchy.xtra.model.ui.Video
import com.github.andreyasadchy.xtra.repository.KickRepository
import com.github.andreyasadchy.xtra.util.KickApiHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

class GameVideosDataSource(
    private val gameId: String?,
    private val gameSlug: String?,
    private val gameName: String?,
    private val videoType: String = "all",
    private val videoSort: String = "views",
    private val videoPeriod: String = "week",
    private val kickRepository: KickRepository,
) : PagingSource<Int, Video>() {

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Video> {
        return try {
            val slug = gameSlug?.trim()?.takeIf { it.isNotBlank() }
                ?: KickApiHelper.toCategorySlug(gameName)
            if (slug.isNullOrBlank()) {
                return LoadResult.Page(data = emptyList(), prevKey = null, nextKey = null)
            }
            val now = System.currentTimeMillis()
            val periodStart = when (videoPeriod) {
                "day" -> now - 24L * 60L * 60L * 1000L
                "week" -> now - 7L * 24L * 60L * 60L * 1000L
                "month" -> now - 30L * 24L * 60L * 60L * 1000L
                else -> null
            }
            val streams = kickRepository.getLivestreams(
                page = 1,
                limit = 12,
                subcategory = slug,
            ).data
            val semaphore = Semaphore(4)
            val videos = coroutineScope {
                streams.mapNotNull { stream ->
                    val channelSlug = stream.channel?.slug?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val channelId = stream.channelId?.toString()
                    async {
                        semaphore.withPermit {
                            runCatching {
                                kickRepository.getChannelVideosPage(
                                    channelSlug = channelSlug,
                                    channelId = channelId,
                                    limit = 8,
                                )?.videos.orEmpty()
                            }.getOrDefault(emptyList())
                        }
                    }
                }.awaitAll()
            }.flatten()

            val deduped = LinkedHashMap<String, Video>()
            videos.forEach { video ->
                val matchesCategory =
                    (video.gameSlug?.equals(slug, true) == true) ||
                        (!gameName.isNullOrBlank() && video.gameName.equals(gameName, true)) ||
                        (!gameId.isNullOrBlank() && video.gameId == gameId) ||
                        video.gameSlug.isNullOrBlank()
                if (matchesCategory) {
                    val key = video.id ?: "${video.channelLogin}:${video.url}"
                    if (key !in deduped) deduped[key] = video
                }
            }

            val filtered = deduped.values.asSequence()
                .filter { video ->
                    when (videoType) {
                        "all" -> true
                        "archive" -> video.type.equals("ARCHIVE", true) || video.type.isNullOrBlank()
                        "highlight" -> video.type.equals("HIGHLIGHT", true)
                        "upload" -> video.type.equals("UPLOAD", true)
                        else -> true
                    }
                }
                .filter { video ->
                    val start = periodStart ?: return@filter true
                    val ts = video.uploadDate?.let { KickApiHelper.parseIso8601DateUTC(it) } ?: return@filter false
                    ts >= start
                }
                .let { seq ->
                    when (videoSort) {
                        "time" -> seq.sortedByDescending { it.uploadDate?.let(KickApiHelper::parseIso8601DateUTC) ?: Long.MIN_VALUE }
                        else -> seq.sortedWith(
                            compareByDescending<Video> { it.viewCount ?: -1 }
                                .thenByDescending { it.uploadDate?.let(KickApiHelper::parseIso8601DateUTC) ?: Long.MIN_VALUE }
                        )
                    }
                }
                .toList()

            LoadResult.Page(data = filtered, prevKey = null, nextKey = null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LoadResult.Error(e)
        }
    }

    override fun getRefreshKey(state: PagingState<Int, Video>): Int? {
        return state.anchorPosition?.let { anchorPosition ->
            val anchorPage = state.closestPageToPosition(anchorPosition)
            anchorPage?.prevKey?.plus(1) ?: anchorPage?.nextKey?.minus(1)
        }
    }
}
