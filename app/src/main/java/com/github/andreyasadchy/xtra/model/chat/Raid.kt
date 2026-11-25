package com.github.andreyasadchy.xtra.model.chat

import com.github.andreyasadchy.xtra.util.KickApiHelper

class Raid(
    val raidId: String? = null,
    val targetId: String? = null,
    val targetLogin: String? = null,
    val targetName: String? = null,
    val targetImageURL: String? = null,
    val targetProfileImage: String? = targetImageURL,
    val viewerCount: Int? = null,
    val countdownSeconds: Int? = null,
    val openStream: Boolean = true,
) {
    val targetLogo: String?
        get() = KickApiHelper.getTemplateUrl(targetProfileImage ?: targetImageURL, "profileimage")
            ?: KickApiHelper.getDefaultProfilePicture(targetId, targetLogin ?: targetName)

    val targetImage: String?
        get() = targetLogo
}
