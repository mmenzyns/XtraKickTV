package com.github.andreyasadchy.xtra.model.kick.api.game

import com.github.andreyasadchy.xtra.model.kick.api.Pagination
import kotlinx.serialization.Serializable

@Serializable
class GamesResponse(
    val data: List<Game>,
    val pagination: Pagination? = null,
)