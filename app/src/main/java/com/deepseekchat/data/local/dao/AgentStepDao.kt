package com.deepseekchat.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.deepseekchat.data.local.entity.AgentStepEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface AgentStepDao {

    @Query("SELECT * FROM agent_steps WHERE conversationId = :conversationId ORDER BY createdAt ASC, branchIndex ASC")
    fun observeStepsForConversation(conversationId: String): Flow<List<AgentStepEntity>>

    @Query("SELECT * FROM agent_steps WHERE messageId = :messageId ORDER BY stepIndex ASC, branchIndex ASC, createdAt ASC")
    fun observeStepsForMessage(messageId: String): Flow<List<AgentStepEntity>>

    @Query("SELECT * FROM agent_steps WHERE messageId = :messageId ORDER BY stepIndex ASC, branchIndex ASC, createdAt ASC")
    suspend fun getStepsForMessageOnce(messageId: String): List<AgentStepEntity>

    @Query("SELECT * FROM agent_steps WHERE id = :stepId LIMIT 1")
    suspend fun getStepById(stepId: String): AgentStepEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStep(step: AgentStepEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSteps(steps: List<AgentStepEntity>)

    @Query("UPDATE agent_steps SET isActive = 0 WHERE messageId = :messageId")
    suspend fun clearActiveForMessage(messageId: String)

    @Query("UPDATE agent_steps SET isActive = 1 WHERE id IN (:stepIds)")
    suspend fun markStepsActive(stepIds: List<String>)

    @Query("DELETE FROM agent_steps WHERE messageId = :messageId")
    suspend fun deleteStepsForMessage(messageId: String)
}
