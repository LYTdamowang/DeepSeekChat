package com.deepseekchat.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "memory_cards")
data class MemoryCardEntity(
    @PrimaryKey val id: String,
    val category: String = "偏好",
    val content: String,
    val enabled: Boolean = true,
    val sourceConversationId: String? = null,
    val createdAt: Long,
    val updatedAt: Long
)
