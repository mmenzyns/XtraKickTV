package com.github.andreyasadchy.xtra.model.ui

import android.os.Parcelable
import com.github.andreyasadchy.xtra.util.KickApiHelper
import kotlinx.parcelize.Parcelize
import java.io.File

@Parcelize
class Game(
    val gameId: String? = null,
    val gameSlug: String? = null,
    val gameName: String? = null,
    val boxArtUrl: String? = null,
    var viewersCount: Int? = null,
    var broadcastersCount: Int? = null,
    val followersCount: Int? = null,
    var tags: List<Tag>? = null,
    val vodPosition: Int? = null,
    val vodDuration: Int? = null,
    var followAccount: Boolean = false,
    val followLocal: Boolean = false,
) : Parcelable {

    // Compatibility aliases for XtraATV TV UI
    val id: String? get() = gameId
    val slug: String? get() = gameSlug
    val name: String? get() = gameName
    val boxArtURL: String? get() = boxArtUrl
    var viewerCount: Int?
        get() = viewersCount
        set(value) { viewersCount = value }
    var broadcasterCount: Int?
        get() = broadcastersCount
        set(value) { broadcastersCount = value }
    val followerCount: Int? get() = followersCount
    var accountFollow: Boolean
        get() = followAccount
        set(value) { followAccount = value }
    val localFollow: Boolean get() = followLocal

    val boxArt: String?
        get() = boxArtUrl
            ?.takeUnless { it.startsWith("/") && !File(it).exists() }
            ?.let { KickApiHelper.getTemplateUrl(it, "game") }
}
