package com.github.andreyasadchy.xtra.ui.following.streams

import android.content.Context
import androidx.core.content.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.cachedIn
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.repository.FollowedLiveStreamsRepository
import com.github.andreyasadchy.xtra.repository.datasource.FollowedStreamsDataSource
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest

class FollowedStreamsViewModel(
    private val applicationContext: Context,
    private val followedLiveStreamsRepository: FollowedLiveStreamsRepository,
) : ViewModel() {

    val sortState = MutableStateFlow(applicationContext.prefs().getString(C.TV_FOLLOWED_LIVE_SORT, "viewers") ?: "viewers")
    val sortText = MutableStateFlow<CharSequence?>(null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val flow = sortState.flatMapLatest {
        Pager(
            if (applicationContext.prefs().getString(C.COMPACT_STREAMS, "disabled") != "disabled") {
                PagingConfig(pageSize = 30, prefetchDistance = 10, initialLoadSize = 30)
            } else {
                PagingConfig(pageSize = 30, prefetchDistance = 3, initialLoadSize = 30)
            }
        ) {
            createSource()
        }.flow
    }.cachedIn(viewModelScope)

    fun setSort(sort: String) {
        applicationContext.prefs().edit {
            putString(C.TV_FOLLOWED_LIVE_SORT, sort)
        }
        sortState.value = sort
    }

    /** Source of the list, also used by the player to load the list again (the other streams, left / right). */
    fun createSource() = FollowedStreamsDataSource(
        followedLiveStreamsRepository = followedLiveStreamsRepository,
        sort = sortState.value,
    )

    companion object {
        val FollowedStreamsViewModelFactory = viewModelFactory {
            initializer {
                val application = (this[APPLICATION_KEY] as XtraApp)
                FollowedStreamsViewModel(application.applicationContext, application.xtraModule.followedLiveStreamsRepository)
            }
        }
    }
}
