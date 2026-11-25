package com.github.andreyasadchy.xtra.ui.channel.about

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.model.ui.ChannelPanel
import com.github.andreyasadchy.xtra.repository.KickRepository
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class ChannelAboutViewModel(
    private val kickRepository: KickRepository,
) : ViewModel() {

    val integrity = MutableSharedFlow<String?>()

    val description = MutableStateFlow<String?>(null)
    val socialMedias = MutableStateFlow<List<Pair<String?, String?>>?>(null)
    val team = MutableStateFlow<Pair<String?, String?>?>(null)
    val originalName = MutableStateFlow<String?>(null)
    val panels = MutableStateFlow<List<ChannelPanel>?>(null)

    private var isLoading = false

    fun loadAbout(
        channelId: String?,
        channelLogin: String?,
        networkLibrary: String? = null,
        gqlHeaders: Map<String, String> = emptyMap(),
        enableIntegrity: Boolean = false,
    ) {
        val slug = channelLogin?.trim()?.takeIf { it.isNotBlank() } ?: return
        if ((description.value == null || socialMedias.value == null || panels.value == null) && !isLoading) {
            isLoading = true
            viewModelScope.launch {
                try {
                    val channel = kickRepository.getChannel(slug, prefetchBadgeCatalog = false)
                    description.value = channel.user?.bio.orEmpty()
                    socialMedias.value = buildList {
                        channel.user?.twitter?.takeIf { it.isNotBlank() }?.let { add("Twitter" to it) }
                        channel.user?.youtube?.takeIf { it.isNotBlank() }?.let { add("YouTube" to it) }
                        channel.user?.instagram?.takeIf { it.isNotBlank() }?.let { add("Instagram" to it) }
                        channel.user?.discord?.takeIf { it.isNotBlank() }?.let { add("Discord" to it) }
                        channel.user?.tiktok?.takeIf { it.isNotBlank() }?.let { add("TikTok" to it) }
                        channel.user?.facebook?.takeIf { it.isNotBlank() }?.let { add("Facebook" to it) }
                    }
                    team.value = null to null
                    val links = runCatching { kickRepository.getChannelLinks(slug) }.getOrDefault(emptyList())
                    panels.value = links.map { link ->
                        ChannelPanel(
                            title = link.title,
                            imageUrl = link.image?.url ?: link.thumbnail?.url,
                            linkUrl = link.link,
                            description = link.description,
                        )
                    }
                } catch (_: Exception) {
                }
                isLoading = false
            }
        }
    }

    companion object {
        val ChannelAboutViewModelFactory = viewModelFactory {
            initializer {
                val application = (this[APPLICATION_KEY] as XtraApp)
                ChannelAboutViewModel(application.xtraModule.kickRepository)
            }
        }
    }
}
