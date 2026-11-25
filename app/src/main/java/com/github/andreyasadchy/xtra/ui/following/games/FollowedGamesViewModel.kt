package com.github.andreyasadchy.xtra.ui.following.games

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.cachedIn
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.repository.KickRepository
import com.github.andreyasadchy.xtra.repository.LocalGameFollowsRepository
import com.github.andreyasadchy.xtra.repository.datasource.FollowedGamesDataSource

class FollowedGamesViewModel(
    private val localGameFollowsRepository: LocalGameFollowsRepository,
    private val kickRepository: KickRepository,
) : ViewModel() {

    val flow = Pager(
        PagingConfig(pageSize = 30, prefetchDistance = 10, initialLoadSize = 30)
    ) {
        FollowedGamesDataSource(
            localFollowsGame = localGameFollowsRepository,
            kickRepository = kickRepository,
        )
    }.flow.cachedIn(viewModelScope)

    companion object {
        val FollowedGamesViewModelFactory = viewModelFactory {
            initializer {
                val application = (this[APPLICATION_KEY] as XtraApp)
                val xtraModule = application.xtraModule
                FollowedGamesViewModel(xtraModule.localGameFollowsRepository, xtraModule.kickRepository)
            }
        }
    }
}
