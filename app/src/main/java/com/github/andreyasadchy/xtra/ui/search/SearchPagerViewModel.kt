package com.github.andreyasadchy.xtra.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.repository.KickRepository
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class SearchPagerViewModel(
    private val kickRepository: KickRepository,
) : ViewModel() {

    val integrity = MutableSharedFlow<String?>()
    val userResult = MutableStateFlow<Pair<String?, String?>?>(null)
    private var isLoading = false

    fun loadUserResult(
        checkedId: Int,
        result: String,
        networkLibrary: String? = null,
        gqlHeaders: Map<String, String> = emptyMap(),
        enableIntegrity: Boolean = false,
    ) {
        if (userResult.value == null && !isLoading) {
            isLoading = true
            viewModelScope.launch {
                try {
                    val slug = result.trim()
                    val channel = runCatching {
                        if (slug.isNotBlank()) kickRepository.getChannel(slug, prefetchBadgeCatalog = false) else null
                    }.getOrNull()
                    userResult.value = if (channel != null) {
                        Pair(null, null)
                    } else {
                        Pair("UserDoesNotExist", null)
                    }
                } catch (_: Exception) {
                } finally {
                    isLoading = false
                }
            }
        }
    }

    companion object {
        val SearchPagerViewModelFactory = viewModelFactory {
            initializer {
                val application = (this[APPLICATION_KEY] as XtraApp)
                SearchPagerViewModel(application.xtraModule.kickRepository)
            }
        }
    }
}
