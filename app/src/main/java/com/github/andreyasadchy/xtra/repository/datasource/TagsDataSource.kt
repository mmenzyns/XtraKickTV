package com.github.andreyasadchy.xtra.repository.datasource

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.github.andreyasadchy.xtra.model.ui.Tag
import com.github.andreyasadchy.xtra.repository.KickRepository
import kotlinx.coroutines.CancellationException

class TagsDataSource(
    private val query: String,
    private val kickRepository: KickRepository,
) : PagingSource<Int, Tag>() {

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Tag> {
        return if (query.isNotBlank()) {
            try {
                val search = kickRepository.searchWebsite(query.trim())
                val tags = search.categories
                    .flatMap { it.tags.orEmpty() }
                    .map { it.trim() }
                    .filter { it.isNotBlank() && it.contains(query.trim(), ignoreCase = true) }
                    .distinct()
                    .map { Tag(id = it, name = it) }
                LoadResult.Page(data = tags, prevKey = null, nextKey = null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LoadResult.Error(e)
            }
        } else {
            LoadResult.Page(data = emptyList(), prevKey = null, nextKey = null)
        }
    }

    override fun getRefreshKey(state: PagingState<Int, Tag>): Int? {
        return state.anchorPosition?.let { anchorPosition ->
            val anchorPage = state.closestPageToPosition(anchorPosition)
            anchorPage?.prevKey?.plus(1) ?: anchorPage?.nextKey?.minus(1)
        }
    }
}
