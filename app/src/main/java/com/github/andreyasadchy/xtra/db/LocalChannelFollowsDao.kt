package com.github.andreyasadchy.xtra.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.github.andreyasadchy.xtra.model.ui.LocalChannelFollow

@Dao
interface LocalChannelFollowsDao {

    @Query("SELECT * FROM local_follows")
    fun getAll(): List<LocalChannelFollow>

    @Query("SELECT * FROM local_follows WHERE userId = :id")
    fun getById(id: String): LocalChannelFollow?

    @Query(
        """
        SELECT * FROM local_follows
        WHERE (:userId IS NOT NULL AND userId = :userId)
            OR (:userLogin IS NOT NULL AND userLogin = :userLogin)
        """
    )
    fun getByUserIdOrLogin(userId: String?, userLogin: String?): List<LocalChannelFollow>

    @Insert
    fun insert(item: LocalChannelFollow): Long

    @Query("DELETE FROM local_follows")
    fun deleteAll()

    @Delete
    fun delete(item: LocalChannelFollow)

    @Update
    fun update(item: LocalChannelFollow)

    @Update
    fun updateAll(items: List<LocalChannelFollow>)
}
