package com.github.andreyasadchy.xtra.ui.search.channels

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import androidx.paging.PagingDataAdapter
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.request.target
import coil3.request.transformations
import coil3.transform.CircleCropTransformation
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.databinding.FragmentSearchChannelsListItemBinding
import com.github.andreyasadchy.xtra.model.ui.User
import com.github.andreyasadchy.xtra.ui.channel.ChannelPagerFragmentDirections
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.KickApiHelper
import com.github.andreyasadchy.xtra.util.prefs

class ChannelSearchAdapter(
    private val fragment: Fragment,
) : PagingDataAdapter<User, ChannelSearchAdapter.PagingViewHolder>(
    object : DiffUtil.ItemCallback<User>() {
        override fun areItemsTheSame(oldItem: User, newItem: User): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: User, newItem: User): Boolean = true
    }) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PagingViewHolder {
        val binding = FragmentSearchChannelsListItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return PagingViewHolder(binding, fragment)
    }

    override fun onBindViewHolder(holder: PagingViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class PagingViewHolder(
        private val binding: FragmentSearchChannelsListItemBinding,
        private val fragment: Fragment,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: User?) {
            with(binding) {
                if (item != null) {
                    val context = fragment.requireContext()
                    root.setOnClickListener {
                        fragment.findNavController().navigate(
                            ChannelPagerFragmentDirections.actionGlobalChannelPagerFragment(
                                channelId = item.id,
                                channelLogin = item.login,
                                channelName = item.name,
                                channelImage = item.profileImage,
                            )
                        )
                    }
                    // the channels of the search without a picture get the one of Kick for them
                    val picture = item.profileImage ?: KickApiHelper.getDefaultProfilePicture(item.id, item.login)
                    // an offline channel is dimmed (a recycled row may have been one)
                    val offline = item.isLive != true && item.liveViewers == null
                    userImage.alpha = if (offline) 0.55f else 1f
                    if (picture != null) {
                        userImage.visibility = View.VISIBLE
                        fragment.requireContext().imageLoader.enqueue(
                            ImageRequest.Builder(fragment.requireContext()).apply {
                                data(picture)
                                if (context.prefs().getBoolean(C.UI_ROUND_USER_IMAGE, true)) {
                                    transformations(CircleCropTransformation())
                                }
                                crossfade(true)
                                target(userImage)
                            }.build()
                        )
                    } else {
                        userImage.visibility = View.GONE
                    }
                    if (item.name != null) {
                        userName.visibility = View.VISIBLE
                        userName.text = if (item.login != null && !item.login.equals(item.name, true)) {
                            when (context.prefs().getString(C.UI_NAME_DISPLAY, "0")) {
                                "0" -> "${item.name}(${item.login})"
                                "1" -> item.name
                                else -> item.login
                            }
                        } else {
                            item.name
                        }
                    } else {
                        userName.visibility = View.GONE
                    }
                    if (item.followerCount != null) {
                        userFollowers.visibility = View.VISIBLE
                        val count = item.followerCount ?: 0
                        userFollowers.text = context.resources.getQuantityString(
                            R.plurals.followers,
                            count,
                            KickApiHelper.formatCount(count, context.prefs().getBoolean(C.UI_TRUNCATE_VIEW_COUNT, true))
                        )
                    } else {
                        userFollowers.visibility = View.GONE
                    }
                    if (item.isLive == true) {
                        typeText.visibility = View.VISIBLE
                        typeText.text = context.getString(R.string.live)
                    } else {
                        typeText.visibility = View.GONE
                    }
                    if (liveBadge != null) {
                        val live = item.isLive == true || item.liveViewers != null
                        userRing?.visibility = if (live) View.VISIBLE else View.INVISIBLE
                        liveBadge.visibility = if (live) View.VISIBLE else View.GONE
                        favoriteStar?.visibility = if (com.github.andreyasadchy.xtra.ui.tv.TvFavorites.isFavorite(item.login)) View.VISIBLE else View.GONE
                        typeText.visibility = View.GONE
                        item.name?.let { userName.text = it }
                        root.setOnFocusChangeListener { _, hasFocus -> com.github.andreyasadchy.xtra.ui.view.TvMarquee.update(userName, hasFocus) }
                        com.github.andreyasadchy.xtra.ui.view.TvMarquee.update(userName, root.hasFocus())
                        if (offline) {
                            val followers = userFollowers.text.takeIf { item.followerCount != null }
                            userFollowers.text = listOfNotNull(context.getString(R.string.offline), followers).joinToString(" · ")
                            userFollowers.visibility = View.VISIBLE
                        }
                    } else if (offline) {
                        typeText.visibility = View.VISIBLE
                        typeText.text = context.getString(R.string.offline)
                    }
                }
            }
        }
    }
}