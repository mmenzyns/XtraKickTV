package com.github.andreyasadchy.xtra.repository.datasource

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.github.andreyasadchy.xtra.model.ui.Video
import com.github.andreyasadchy.xtra.repository.KickRepository
import com.github.andreyasadchy.xtra.repository.LocalChannelFollowsRepository
import com.github.andreyasadchy.xtra.util.KickApiHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

class FollowedVideosDataSource(
    private val localChannelFollowsRepository: LocalChannelFollowsRepository,
    private val kickRepository: KickRepository,
    private val videoType: String = "all",
    private val videoSort: String = "time",
    private val videoPeriod: String = "all",
) : PagingSource<Int, Video>() {

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Video> {
        return try {
            val follows = localChannelFollowsRepository.loadFollows()
            if (follows.isEmpty()) {
                return LoadResult.Page(data = emptyList(), prevKey = null, nextKey = null)
            }
            val now = System.currentTimeMillis()
            val periodStart = when (videoPeriod) {
                "day" -> now - 24L * 60L * 60L * 1000L
                "week" -> now - 7L * 24L * 60L * 60L * 1000L
                "month" -> now - 30L * 24L * 60L * 60L * 1000L
                else -> null
            }
            val semaphore = Semaphore(4)
            val collected = coroutineScope {
                follows.take(30).mapNotNull { follow ->
                    val slug = follow.userLogin?.trim()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    async {
                        semaphore.withPermit {
                            runCatching {
                                kickRepository.getChannelVideosPage(
                                    channelSlug = slug,
                                    channelId = follow.userId,
                                    limit = 10,
                                )?.videos.orEmpty()
                            }.getOrDefault(emptyList())
                        }
                    }
                }.awaitAll()
            }.flatten()

            val deduped = LinkedHashMap<String, Video>()
            collected.forEach { video ->
                val key = video.id ?: "${video.channelLogin}:${video.url}:${video.uploadDate}"
                if (key !in deduped) {
                    deduped[key] = video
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
                        "views" -> seq.sortedWith(
                            compareByDescending<Video> { it.viewCount ?: -1 }
                                .thenByDescending { it.uploadDate?.let(KickApiHelper::parseIso8601DateUTC) ?: Long.MIN_VALUE }
                        )
                        else -> seq.sortedByDescending { it.uploadDate?.let(KickApiHelper::parseIso8601DateUTC) ?: Long.MIN_VALUE }
                    }
                }
                .toList()

            LoadResult.Page(
                data = filtered,
                prevKey = null,
                nextKey = null,
            )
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
