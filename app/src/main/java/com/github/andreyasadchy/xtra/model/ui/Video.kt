package com.github.andreyasadchy.xtra.model.ui

import android.os.Parcelable
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.KickApiHelper
import kotlinx.parcelize.Parcelize

@Parcelize
class Video(
    val id: String? = null,
    val source: String? = C.KICK,
    val url: String? = null,
    val channelId: String? = null,
    val channelLogin: String? = null,
    val channelName: String? = null,
    val title: String? = null,
    val uploadDate: String? = null,
    val thumbnailUrl: String? = null,
    val viewCount: Int? = null,
    val type: String? = null,
    val duration: String? = null,
    var gameId: String? = null,
    var gameSlug: String? = null,
    var gameName: String? = null,
    var profileImageUrl: String? = null,
    val animatedPreviewURL: String? = null,
    val uuid: String? = null,
    val slug: String? = null,
    val vodId: String? = null,
    val status: String? = null,
) : Parcelable {

    /** True when Kick withholds the recording behind a subscription. */
    val isSubscriberOnly: Boolean
        get() = status == "subscriber_only"

    // Compatibility aliases for XtraATV TV UI
    var channelImageURL: String?
        get() = profileImageUrl
        set(value) { profileImageUrl = value }
    val thumbnailURL: String? get() = thumbnailUrl
    val createdAt: String? get() = uploadDate
    val durationSeconds: Int?
        get() = duration?.let { KickApiHelper.getDuration(it)?.toInt() }
    val channelImage: String? get() = channelLogo

    val thumbnail: String?
        get() = KickApiHelper.getTemplateUrl(thumbnailUrl, "video")

    val channelLogo: String?
        get() = KickApiHelper.getTemplateUrl(profileImageUrl, "profileimage")
            ?: KickApiHelper.getDefaultProfilePicture(channelId, channelLogin ?: channelName)
}
