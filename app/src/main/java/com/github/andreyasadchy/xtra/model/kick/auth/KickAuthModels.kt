package com.github.andreyasadchy.xtra.model.kick.auth

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class KickOAuthTokenResponse(
    @SerialName("access_token")
    val accessToken: String? = null,
    @SerialName("refresh_token")
    val refreshToken: String? = null,
    @SerialName("expires_in")
    val expiresIn: Long? = null,
    @SerialName("token_type")
    val tokenType: String? = null,
    val scope: String? = null,
)

@Serializable
data class KickUsersResponse(
    val data: List<KickUserData> = emptyList(),
)

@Serializable
data class KickUserData(
    @SerialName("user_id")
    val id: Long? = null,
    val name: String? = null,
    @SerialName("channel_slug")
    val channelSlug: String? = null,
)

@Serializable
data class KickChatSendResponse(
    val data: KickChatSendData? = null,
    val status: String? = null,
    val message: String? = null,
)

@Serializable
data class KickChatSendData(
    @SerialName("is_sent")
    val isSent: Boolean? = null,
    @SerialName("message_id")
    val messageId: String? = null,
)
