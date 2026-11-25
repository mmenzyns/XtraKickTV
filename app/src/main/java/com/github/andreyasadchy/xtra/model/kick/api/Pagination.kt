package com.github.andreyasadchy.xtra.model.kick.api

import kotlinx.serialization.Serializable

@Serializable
class Pagination(
    val cursor: String? = null,
)