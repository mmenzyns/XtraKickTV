package com.github.andreyasadchy.xtra.repository.datasource

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.repository.FollowedLiveStreamsRepository
import com.github.andreyasadchy.xtra.ui.tv.TvBlacklist
import com.github.andreyasadchy.xtra.ui.tv.TvFavorites
import kotlinx.coroutines.CancellationException

class FollowedStreamsDataSource(
    private val followedLiveStreamsRepository: FollowedLiveStreamsRepository,
    private val sort: String = "viewers",
    private val forceRefresh: Boolean = false,
) : PagingSource<Int, Stream>() {

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Stream> {
        return try {
            val result = followedLiveStreamsRepository.loadLiveFollowed(
                forceRefresh = forceRefresh,
                allowPerChannelFallback = false,
            )
            val filtered = TvBlacklist.filterStreams(result.items).toMutableList()
            if (sort == "alpha") {
                filtered.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.channelName ?: it.channelLogin ?: "" })
            } else {
                filtered.sortByDescending { it.viewerCount ?: -1 }
            }
            LoadResult.Page(
                data = TvFavorites.sort(filtered),
                prevKey = null,
                nextKey = null,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LoadResult.Error(e)
        }
    }

    override fun getRefreshKey(state: PagingState<Int, Stream>): Int? {
        return state.anchorPosition?.let { anchorPosition ->
            val anchorPage = state.closestPageToPosition(anchorPosition)
            anchorPage?.prevKey?.plus(1) ?: anchorPage?.nextKey?.minus(1)
        }
    }
}
