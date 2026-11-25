package com.github.andreyasadchy.xtra.model.ui

import android.os.Parcelable
import com.github.andreyasadchy.xtra.util.KickApiHelper
import kotlinx.parcelize.Parcelize

@Parcelize
class User(
    val channelId: String? = null,
    val channelLogin: String? = null,
    val channelName: String? = null,
    val type: String? = null,
    val broadcasterType: String? = null,
    var profileImageUrl: String? = null,
    val createdAt: String? = null,
    val followersCount: Int? = null,
    val bannerImageURL: String? = null,
    var followedAt: String? = null,
    var lastBroadcast: String? = null,
    val isLive: Boolean? = false,
    val stream: Stream? = null,
    var followAccount: Boolean = false,
    val followLocal: Boolean = false,
    /** TV, followed channels: the category and the viewers of the stream when the channel is live. */
    var liveGame: String? = null,
    var liveViewers: Int? = null,
    val description: String? = null,
) : Parcelable {

    // Compatibility aliases for XtraATV TV UI
    val id: String? get() = channelId
    val login: String? get() = channelLogin
    val name: String? get() = channelName
    var profileImageURL: String?
        get() = profileImageUrl
        set(value) { profileImageUrl = value }
    val followerCount: Int? get() = followersCount
    var accountFollow: Boolean
        get() = followAccount
        set(value) { followAccount = value }
    val localFollow: Boolean get() = followLocal

    val profileImage: String?
        get() = channelLogo

    val channelLogo: String?
        get() = KickApiHelper.getTemplateUrl(profileImageUrl, "profileimage")
            ?: KickApiHelper.getDefaultProfilePicture(channelId, channelLogin ?: channelName)

    val bannerUrl: String?
        get() = bannerImageURL?.takeIf { it.isNotBlank() }
            ?: KickApiHelper.getDefaultBanner(channelId, channelLogin ?: channelName)
}
