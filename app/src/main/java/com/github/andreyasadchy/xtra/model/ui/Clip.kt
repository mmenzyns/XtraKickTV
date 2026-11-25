package com.github.andreyasadchy.xtra.model.ui

import android.os.Parcelable
import com.github.andreyasadchy.xtra.util.KickApiHelper
import kotlinx.parcelize.Parcelize

@Parcelize
class Clip(
    val id: String? = null,
    val channelId: String? = null,
    val channelName: String? = null,
    val clipUrl: String? = null,
    val replayStartTime: String? = null,
    val videoId: String? = null,
    var gameId: String? = null,
    val title: String? = null,
    val viewCount: Int? = null,
    val uploadDate: String? = null,
    val thumbnailUrl: String? = null,
    val duration: Double? = null,
    val vodOffset: Int? = null,
    var gameSlug: String? = null,
    var gameName: String? = null,
    var channelLogin: String? = null,
    var profileImageUrl: String? = null,
    val videoAnimatedPreviewURL: String? = null,
    val creatorId: String? = null,
    val creatorLogin: String? = null,
    val creatorName: String? = null,
    val creatorProfileImageUrl: String? = null,
) : Parcelable {

    // Compatibility aliases for XtraATV TV UI
    var channelImageURL: String?
        get() = profileImageUrl
        set(value) { profileImageUrl = value }
    val thumbnailURL: String? get() = thumbnailUrl
    val createdAt: String? get() = uploadDate
    val durationSeconds: Int? get() = duration?.toInt()
    val videoOffsetSeconds: Int? get() = vodOffset
    val videoCreatedAt: String? get() = replayStartTime
    val channelImage: String? get() = channelLogo

    val thumbnail: String?
        get() = KickApiHelper.getTemplateUrl(thumbnailUrl, "clip")

    val channelLogo: String?
        get() = KickApiHelper.getTemplateUrl(profileImageUrl, "profileimage")
            ?: KickApiHelper.getDefaultProfilePicture(channelId, channelLogin ?: channelName)

    val creatorLogo: String?
        get() = KickApiHelper.getTemplateUrl(creatorProfileImageUrl, "profileimage")
            ?: KickApiHelper.getDefaultProfilePicture(creatorId, creatorLogin ?: creatorName)
}
