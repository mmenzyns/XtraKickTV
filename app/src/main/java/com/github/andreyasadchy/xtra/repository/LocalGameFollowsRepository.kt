package com.github.andreyasadchy.xtra.repository

import com.github.andreyasadchy.xtra.db.LocalGameFollowsDao
import com.github.andreyasadchy.xtra.model.ui.LocalGameFollow
import com.github.andreyasadchy.xtra.util.KickApiHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import java.io.File

class LocalGameFollowsRepository(
    private val localGameFollowsDao: LocalGameFollowsDao,
) {
    private val _followsChanged = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val followsChanged: SharedFlow<Unit> = _followsChanged.asSharedFlow()

    fun notifyFollowsChanged() {
        _followsChanged.tryEmit(Unit)
    }

    suspend fun getAll() = loadFollows()

    suspend fun loadFollows() = withContext(Dispatchers.IO) {
        localGameFollowsDao.getAll()
    }

    suspend fun getById(id: String) = withContext(Dispatchers.IO) {
        localGameFollowsDao.getById(id)
    }

    suspend fun getFollowByGameId(id: String) = getById(id)

    suspend fun getFollowByIdOrSlug(id: String?, slug: String?) = withContext(Dispatchers.IO) {
        val cleanSlug = slug?.trim()?.takeIf { it.isNotBlank() }
        val sanitizedId = KickApiHelper.sanitizeGameId(id, cleanSlug)
        if (sanitizedId.isNullOrBlank() && cleanSlug.isNullOrBlank()) null
        else localGameFollowsDao.getByIdOrSlug(sanitizedId, cleanSlug)
    }

    suspend fun save(item: LocalGameFollow) = saveFollow(item)

    suspend fun saveFollow(item: LocalGameFollow) = withContext(Dispatchers.IO) {
        item.gameId = KickApiHelper.sanitizeGameId(item.gameId, item.gameSlug)
        localGameFollowsDao.insert(item)
        _followsChanged.tryEmit(Unit)
    }

    suspend fun delete(item: LocalGameFollow) = deleteFollow(item)

    suspend fun deleteFollow(item: LocalGameFollow) = withContext(Dispatchers.IO) {
        item.boxArt?.let {
            if (it.isNotBlank() && it.startsWith("/")) {
                File(it).delete()
            }
        }
        localGameFollowsDao.delete(item)
        _followsChanged.tryEmit(Unit)
    }

    suspend fun update(item: LocalGameFollow) = updateFollow(item)

    suspend fun updateFollow(item: LocalGameFollow, notify: Boolean = true) = withContext(Dispatchers.IO) {
        localGameFollowsDao.update(item)
        if (notify) {
            _followsChanged.tryEmit(Unit)
        }
    }

    suspend fun updateFollows(items: List<LocalGameFollow>, notify: Boolean = true) = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext
        localGameFollowsDao.updateAll(items)
        if (notify) {
            _followsChanged.tryEmit(Unit)
        }
    }
}
