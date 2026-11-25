package com.github.andreyasadchy.xtra.model.chat

class ChatMessage(
    val type: Int = SYSTEM_MESSAGE,
    val id: String? = null,
    val userId: String? = null,
    val userLogin: String? = null,
    val userName: String? = null,
    val message: String? = null,
    val color: String? = null,
    val emotes: List<ChatEmote>? = null,
    val badges: List<Badge>? = null,
    val gif: String? = null,
    val isAction: Boolean = false,
    val isFirst: Boolean = false,
    val bits: Int? = null,
    val systemMsg: String? = null,
    val msgId: String? = null,
    val targetMsgId: String? = null,
    val reward: ChannelPointReward? = null,
    val reply: Reply? = null,
    val isReply: Boolean = reply != null,
    val replyParent: ChatMessage? = null,
    val timestamp: Long? = null,
    val fullMsg: String? = null,
    val isDeleted: Boolean = false,
    val kicksDonation: KicksDonation? = null,
    val giftedSubInfo: GiftedSubInfo? = null,
    var translatedMessage: String? = null,
    var translationFailed: Boolean = false,
    var messageLanguage: String? = null,
    val noticeIcon: Int? = null,
    val roomId: String? = null,
    val sourceRoomId: String? = null,
    @Volatile
    var sourceChannelAvatar: String? = null,
    @Volatile
    var sourceChannelName: String? = null,
) {
    /** Deleted by a moderator (or its author timed out / banned): shown grey and struck through, or hidden. */
    @Volatile
    var deleted: Boolean = isDeleted

    @Volatile
    var visualParitySlot: Int? = null

    fun copyContent(
        timestamp: Long? = this.timestamp,
        isDeleted: Boolean = this.isDeleted || this.deleted,
    ): ChatMessage = ChatMessage(
        type = type,
        id = id,
        userId = userId,
        userLogin = userLogin,
        userName = userName,
        message = message,
        color = color,
        emotes = emotes,
        badges = badges,
        gif = gif,
        isAction = isAction,
        isFirst = isFirst,
        bits = bits,
        systemMsg = systemMsg,
        msgId = msgId,
        targetMsgId = targetMsgId,
        reward = reward,
        reply = reply,
        isReply = isReply,
        replyParent = replyParent,
        timestamp = timestamp,
        fullMsg = fullMsg,
        isDeleted = isDeleted,
        kicksDonation = kicksDonation,
        giftedSubInfo = giftedSubInfo,
        translatedMessage = translatedMessage,
        translationFailed = translationFailed,
        messageLanguage = messageLanguage,
        noticeIcon = noticeIcon,
        roomId = roomId,
        sourceRoomId = sourceRoomId,
        sourceChannelAvatar = sourceChannelAvatar,
        sourceChannelName = sourceChannelName,
    )

    companion object {
        const val SYSTEM_MESSAGE = 0
        const val USER_MESSAGE = 1
        const val REPLY_MESSAGE = 2
        const val NOTICE_MESSAGE = 3
    }
}
