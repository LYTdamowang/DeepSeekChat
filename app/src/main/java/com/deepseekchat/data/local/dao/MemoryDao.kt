package com.deepseekchat.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.deepseekchat.data.local.entity.MemoryCardEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface MemoryDao {

    @Query("SELECT * FROM memory_cards ORDER BY enabled DESC, updatedAt DESC")
    fun observeAllMemories(): Flow<List<MemoryCardEntity>>

    @Query("SELECT * FROM memory_cards ORDER BY enabled DESC, updatedAt DESC")
    suspend fun getAllMemoriesOnce(): List<MemoryCardEntity>

    @Query("SELECT * FROM memory_cards WHERE enabled = 1 ORDER BY updatedAt DESC LIMIT :limit")
    suspend fun getEnabledMemories(limit: Int = 20): List<MemoryCardEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMemory(memory: MemoryCardEntity)

    @Update
    suspend fun updateMemory(memory: MemoryCardEntity)

    @Query("UPDATE memory_cards SET enabled = :enabled, updatedAt = :updatedAt WHERE id = :id")
    suspend fun setMemoryEnabled(id: String, enabled: Boolean, updatedAt: Long)

    @Query("DELETE FROM memory_cards WHERE id = :id")
    suspend fun deleteMemoryById(id: String)
}
