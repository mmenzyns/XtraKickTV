package com.github.andreyasadchy.xtra.ui.team

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.cachedIn
import com.github.andreyasadchy.xtra.model.ui.Team
import com.github.andreyasadchy.xtra.repository.datasource.TeamMembersDataSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

class TeamViewModel(
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    val integrity = MutableSharedFlow<String?>()

    private val args = TeamFragmentArgs.fromSavedStateHandle(savedStateHandle)
    val team = MutableStateFlow<Team?>(null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val flow = Pager(
        PagingConfig(pageSize = 30, prefetchDistance = 10, initialLoadSize = 30)
    ) {
        TeamMembersDataSource(teamName = args.teamName)
    }.flow.cachedIn(viewModelScope)

    fun loadTeamInfo(
        teamName: String?,
        networkLibrary: String? = null,
        gqlHeaders: Map<String, String> = emptyMap(),
        enableIntegrity: Boolean = false,
    ) {
        // Kick does not provide Twitch-style team endpoints.
    }

    companion object {
        val TeamViewModelFactory = viewModelFactory {
            initializer {
                TeamViewModel(createSavedStateHandle())
            }
        }
    }
}
