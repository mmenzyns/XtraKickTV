package com.github.andreyasadchy.xtra.repository.datasource

import android.util.Log
import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.github.andreyasadchy.xtra.model.ui.User
import com.github.andreyasadchy.xtra.repository.KickRepository
import com.github.andreyasadchy.xtra.repository.KickWebsiteSearchMapper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * The channels matching a search, live and offline, the live ones first.
 *
 * Two searches of Kick: the one of search.kick.com (all the channels, in pages, without pictures) and the one of the
 * website (`kick.com/api/search`, a few channels with their picture). The first page merges them.
 */
class SearchChannelsDataSource(
    private val query: String,
    private val kickRepository: KickRepository,
) : PagingSource<Int, User>() {

    private val emitted = mutableSetOf<String>()

    private companion object {
        const val TAG = "KickSearch"
        const val PER_PAGE = 30
        /** The website search refuses shorter words. */
        const val WEBSITE_MIN_LENGTH = 3
    }

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, User> {
        val words = query.trim()
        if (words.isBlank()) {
            return LoadResult.Page(emptyList(), null, null)
        }
        val page = params.key ?: 1
        if (page == 1) {
            emitted.clear()
        }
        return try {
            coroutineScope {
                val website = async {
                    if (page == 1 && words.length >= WEBSITE_MIN_LENGTH) {
                        attempt("website search") { kickRepository.searchWebsite(words).channels.orEmpty().map(KickWebsiteSearchMapper::toUser) }
                    } else {
                        null
                    }
                }
                val all = attempt("channel search") { kickRepository.searchTypesenseChannels(query = words, page = page, perPage = PER_PAGE) }
                val pictured = website.await()?.getOrNull().orEmpty()
                val byLogin = pictured.associateBy { it.channelLogin?.lowercase() }
                val found = all.getOrNull()?.hits.orEmpty().map { hit ->
                    val user = KickWebsiteSearchMapper.toUser(hit.document)
                    val picture = byLogin[user.channelLogin?.lowercase()]?.profileImageUrl
                    if (user.profileImageUrl.isNullOrBlank() && !picture.isNullOrBlank()) {
                        User(
                            channelId = user.channelId,
                            channelLogin = user.channelLogin,
                            channelName = user.channelName,
                            profileImageUrl = picture,
                            followersCount = user.followersCount,
                            isLive = user.isLive,
                        )
                    } else {
                        user
                    }
                }
                val failure = all.exceptionOrNull()
                if (failure != null && pictured.isEmpty()) {
                    LoadResult.Error(failure)
                } else {
                    val users = (found + pictured)
                        .filter { user -> user.channelLogin?.lowercase()?.let(emitted::add) ?: false }
                        .sortedByDescending { it.isLive == true }
                    val total = all.getOrNull()?.found ?: 0
                    val next = if (found.isNotEmpty() && page * PER_PAGE < total) page + 1 else null
                    LoadResult.Page(users, null, next)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LoadResult.Error(e)
        }
    }

    private suspend fun <T> attempt(name: String, block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "$name failed: ${e.message}")
        Result.failure(e)
    }

    override fun getRefreshKey(state: PagingState<Int, User>): Int? = null
}
