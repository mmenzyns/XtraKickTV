package com.github.andreyasadchy.xtra.repository

import androidx.room.withTransaction
import com.github.andreyasadchy.xtra.db.AppDatabase
import com.github.andreyasadchy.xtra.db.BookmarksDao
import com.github.andreyasadchy.xtra.db.LocalChannelFollowsDao
import com.github.andreyasadchy.xtra.db.OfflineVideosDao
import com.github.andreyasadchy.xtra.model.ui.LocalChannelFollow
import com.github.andreyasadchy.xtra.util.C
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong

class LocalChannelFollowsRepository(
    private val localChannelFollowsDao: LocalChannelFollowsDao,
    private val offlineVideosDao: OfflineVideosDao,
    private val bookmarksDao: BookmarksDao,
    private val database: AppDatabase? = null,
) {
    private val _followsChanged = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val followsChanged: SharedFlow<Unit> = _followsChanged.asSharedFlow()
    private val revision = AtomicLong()
    val changeVersion: Long get() = revision.get()

    fun notifyFollowsChanged() {
        revision.incrementAndGet()
        _followsChanged.tryEmit(Unit)
    }

    suspend fun getAll(): List<LocalChannelFollow> = loadFollows()

    suspend fun getById(id: String): LocalChannelFollow? = withContext(Dispatchers.IO) {
        localChannelFollowsDao.getById(id)
    }

    suspend fun save(item: LocalChannelFollow) = saveFollow(item)

    suspend fun delete(item: LocalChannelFollow) = deleteFollow(item)

    suspend fun update(item: LocalChannelFollow) = updateFollow(item)

    suspend fun deleteOldImages() = withContext(Dispatchers.IO) {
        localChannelFollowsDao.getAll().forEach { item ->
            item.channelLogo?.let {
                if (it.isNotBlank()
                    && !item.userId.isNullOrBlank()
                    && bookmarksDao.getByUserId(item.userId!!).isEmpty()
                    && offlineVideosDao.getByUserId(item.userId!!).isEmpty()
                ) {
                    File(it).delete()
                }
            }
        }
    }

    suspend fun loadFollows(): List<LocalChannelFollow> = withContext(Dispatchers.IO) {
        runTx { dedupeFollows(localChannelFollowsDao.getAll()) }
    }

    suspend fun getFollow(userId: String?, userLogin: String?): LocalChannelFollow? = withContext(Dispatchers.IO) {
        runTx { findExistingFollow(userId, userLogin) }
    }

    suspend fun saveFollow(item: LocalChannelFollow) = withContext(Dispatchers.IO) {
        upsertLocalFollow(item.userId, item.userLogin, item.userName, item.channelLogo, item.sourceMask)
    }

    suspend fun deleteFollow(item: LocalChannelFollow) = withContext(Dispatchers.IO) {
        removeLocalFollow(item.userId, item.userLogin)
    }

    suspend fun updateFollow(item: LocalChannelFollow) = withContext(Dispatchers.IO) {
        localChannelFollowsDao.update(item)
        notifyFollowsChanged()
    }

    suspend fun deleteAllFollows() = withContext(Dispatchers.IO) {
        localChannelFollowsDao.deleteAll()
        notifyFollowsChanged()
    }

    suspend fun reconcileKickFollows(items: List<LocalChannelFollow>, canApply: () -> Boolean): Boolean = withContext(Dispatchers.IO) {
        var changed = false
        try {
            val applied = runTx {
                if (!canApply()) return@runTx false
                val existing = dedupeFollows(localChannelFollowsDao.getAll())
                val byLogin = existing.mapNotNull { item ->
                    item.userLogin?.trim()?.lowercase()?.let { it to item }
                }.toMap()
                val incoming = items.associateBy { it.userLogin?.trim()?.lowercase() }
                require(null !in incoming && "" !in incoming) { "Missing synced Kick login" }
                items.forEach { item ->
                    val saved = byLogin[item.userLogin?.trim()?.lowercase()]
                    if (saved == null) {
                        item.sourceMask = C.FOLLOW_SOURCE_MASK_KICK
                        localChannelFollowsDao.insert(item)
                        changed = true
                    } else {
                        val name = item.userName ?: saved.userName
                        val logo = item.channelLogo ?: saved.channelLogo
                        val mask = saved.sourceMask or C.FOLLOW_SOURCE_MASK_KICK
                        if (name != saved.userName || logo != saved.channelLogo || mask != saved.sourceMask) {
                            saved.userName = name
                            saved.channelLogo = logo
                            saved.sourceMask = mask
                            localChannelFollowsDao.update(saved)
                            changed = true
                        }
                    }
                }
                existing.forEach { item ->
                    if (item.isKickFollow && item.userLogin?.trim()?.lowercase() !in incoming) {
                        if ((item.sourceMask and C.FOLLOW_SOURCE_MASK_LOCAL) != 0) {
                            item.sourceMask = item.sourceMask and C.FOLLOW_SOURCE_MASK_KICK.inv()
                            localChannelFollowsDao.update(item)
                        } else {
                            localChannelFollowsDao.delete(item)
                        }
                        changed = true
                    }
                }
                if (!canApply()) throw FollowSyncChanged()
                true
            }
            if (applied && changed) notifyFollowsChanged()
            applied
        } catch (_: FollowSyncChanged) {
            false
        }
    }

    private class FollowSyncChanged : RuntimeException()

    suspend fun clearKickFollows() = withContext(Dispatchers.IO) {
        val changed = runTx {
            val existing = dedupeFollows(localChannelFollowsDao.getAll())
            var modified = false
            existing.forEach { item ->
                if (item.isKickFollow) {
                    if ((item.sourceMask and C.FOLLOW_SOURCE_MASK_LOCAL) != 0) {
                        item.sourceMask = item.sourceMask and C.FOLLOW_SOURCE_MASK_KICK.inv()
                        localChannelFollowsDao.update(item)
                    } else {
                        localChannelFollowsDao.delete(item)
                    }
                    modified = true
                }
            }
            modified
        }
        if (changed) notifyFollowsChanged()
    }

    suspend fun upsertLocalFollow(
        userId: String?,
        userLogin: String?,
        userName: String?,
        channelLogo: String? = null,
        sourceMask: Int? = null,
    ) = withContext(Dispatchers.IO) {
        runTx { upsertLocalFollowInternal(userId, userLogin, userName, channelLogo, sourceMask) }
        notifyFollowsChanged()
    }

    suspend fun upsertLocalFollows(items: List<LocalChannelFollow>) = withContext(Dispatchers.IO) {
        runTx {
            val existing = dedupeFollows(localChannelFollowsDao.getAll())
            val byId = existing.mapNotNull { item -> item.userId?.let { it to item } }.toMap().toMutableMap()
            val byLogin = existing.mapNotNull { item -> item.userLogin?.lowercase()?.let { it to item } }.toMap().toMutableMap()
            items.forEach { item ->
                if (item.userId.isNullOrBlank() && item.userLogin.isNullOrBlank()) return@forEach
                val saved = item.userId?.let(byId::get) ?: item.userLogin?.lowercase()?.let(byLogin::get)
                val result = if (saved == null) {
                    LocalChannelFollow(item.userId, item.userLogin, item.userName, item.channelLogo, item.sourceMask).also {
                        it.id = localChannelFollowsDao.insert(it).toInt()
                    }
                } else {
                    saved.apply {
                        userId = item.userId?.takeIf { it.isNotBlank() } ?: userId
                        userLogin = item.userLogin?.takeIf { it.isNotBlank() } ?: userLogin
                        userName = item.userName ?: userName
                        channelLogo = item.channelLogo ?: channelLogo
                        sourceMask = sourceMask or item.sourceMask
                    }.also(localChannelFollowsDao::update)
                }
                result.userId?.let { byId[it] = result }
                result.userLogin?.lowercase()?.let { byLogin[it] = result }
            }
        }
        if (items.isNotEmpty()) notifyFollowsChanged()
    }

    suspend fun markKickFollows(logins: Collection<String>, notify: Boolean = true): Int = withContext(Dispatchers.IO) {
        val normalized = logins.mapNotNull { it.trim().takeIf(String::isNotBlank)?.lowercase() }.toSet()
        if (normalized.isEmpty()) return@withContext 0
        val toUpdate = ArrayList<LocalChannelFollow>()
        loadFollows().forEach { existing ->
            val loginKey = existing.userLogin?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return@forEach
            if (loginKey in normalized && !existing.isKickFollow) {
                existing.sourceMask = existing.sourceMask or C.FOLLOW_SOURCE_MASK_KICK
                toUpdate.add(existing)
            }
        }
        if (toUpdate.isNotEmpty()) {
            localChannelFollowsDao.updateAll(toUpdate)
            if (notify) notifyFollowsChanged()
        }
        toUpdate.size
    }

    suspend fun removeLocalFollow(userId: String?, userLogin: String?) = withContext(Dispatchers.IO) {
        runTx {
            findExistingFollow(userId?.takeIf { it.isNotBlank() }, userLogin?.takeIf { it.isNotBlank() })?.let { existing ->
                localChannelFollowsDao.delete(existing)
                notifyFollowsChanged()
            }
        }
    }

    private suspend inline fun <T> runTx(crossinline block: () -> T): T {
        return if (database != null) {
            database.withTransaction { block() }
        } else {
            block()
        }
    }

    private fun upsertLocalFollowInternal(
        userId: String?,
        userLogin: String?,
        userName: String?,
        channelLogo: String? = null,
        sourceMask: Int? = null,
    ) {
        val normalizedUserId = userId?.takeIf { it.isNotBlank() }
        val normalizedUserLogin = userLogin?.takeIf { it.isNotBlank() }
        if (normalizedUserId == null && normalizedUserLogin == null) return
        val existing = findExistingFollow(normalizedUserId, normalizedUserLogin)
        if (existing == null) {
            localChannelFollowsDao.insert(
                LocalChannelFollow(
                    userId = normalizedUserId,
                    userLogin = normalizedUserLogin,
                    userName = userName,
                    channelLogo = channelLogo,
                    sourceMask = sourceMask ?: C.FOLLOW_SOURCE_MASK_LOCAL,
                )
            )
        } else {
            existing.userId = normalizedUserId ?: existing.userId
            existing.userLogin = normalizedUserLogin ?: existing.userLogin
            existing.userName = userName ?: existing.userName
            existing.channelLogo = channelLogo ?: existing.channelLogo
            if (sourceMask != null) {
                existing.sourceMask = existing.sourceMask or sourceMask
            }
            localChannelFollowsDao.update(existing)
        }
    }

    private fun findExistingFollow(userId: String?, userLogin: String?): LocalChannelFollow? {
        val matches = localChannelFollowsDao.getByUserIdOrLogin(
            userId?.takeIf { it.isNotBlank() },
            userLogin?.takeIf { it.isNotBlank() }
        )
        return dedupeFollows(matches).firstOrNull()
    }

    private fun dedupeFollows(items: List<LocalChannelFollow>): List<LocalChannelFollow> {
        if (items.isEmpty()) return items
        val deduped = ArrayList<LocalChannelFollow>()
        val seenIds = HashMap<String, LocalChannelFollow>()
        val seenLogins = HashMap<String, LocalChannelFollow>()

        items.forEach { item ->
            val idKey = item.userId?.trim()?.takeIf { it.isNotEmpty() }
            val loginKey = item.userLogin?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            val existing = idKey?.let(seenIds::get) ?: loginKey?.let(seenLogins::get)

            if (existing == null) {
                deduped += item
                idKey?.let { seenIds[it] = item }
                loginKey?.let { seenLogins[it] = item }
            } else {
                val mergedId = existing.userId ?: item.userId
                val mergedLogin = existing.userLogin ?: item.userLogin
                val mergedName = existing.userName ?: item.userName
                val mergedLogo = existing.channelLogo ?: item.channelLogo
                val mergedSourceMask = existing.sourceMask or item.sourceMask

                var changed = false
                if (existing.userId != mergedId) { existing.userId = mergedId; changed = true }
                if (existing.userLogin != mergedLogin) { existing.userLogin = mergedLogin; changed = true }
                if (existing.userName != mergedName) { existing.userName = mergedName; changed = true }
                if (existing.channelLogo != mergedLogo) { existing.channelLogo = mergedLogo; changed = true }
                if (existing.sourceMask != mergedSourceMask) { existing.sourceMask = mergedSourceMask; changed = true }

                if (changed) localChannelFollowsDao.update(existing)
                idKey?.let { seenIds[it] = existing }
                loginKey?.let { seenLogins[it] = existing }
                localChannelFollowsDao.delete(item)
            }
        }
        return deduped
    }
}
