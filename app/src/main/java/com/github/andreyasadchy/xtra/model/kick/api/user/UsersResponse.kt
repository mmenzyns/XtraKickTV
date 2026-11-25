package com.github.andreyasadchy.xtra.model.kick.api.user

import kotlinx.serialization.Serializable

@Serializable
class UsersResponse(
    val data: List<User>,
)