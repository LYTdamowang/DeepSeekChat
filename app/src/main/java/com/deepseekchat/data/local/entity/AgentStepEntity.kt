package com.deepseekchat.data.local.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "agent_steps",
    foreignKeys = [
        ForeignKey(
            entity = MessageNodeEntity::class,
            parentColumns = ["id"],
            childColumns = ["messageId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index("messageId"),
        Index("parentStepId"),
        Index("conversationId")
    ]
)
data class AgentStepEntity(
    @PrimaryKey val id: String,
    val messageId: String,
    val conversationId: String,
    val parentStepId: String? = null,
    val branchIndex: Int = 0,
    val stepIndex: Int = 1,
    val stepType: String, // "tool" | "analysis" | "final"
    val title: String,
    val toolName: String? = null,
    val model: String,
    val inputSummary: String = "",
    val outputText: String = "",
    val structuredItemsJson: String? = null,
    val status: String = "completed", // "completed" | "error" | "stopped"
    val durationMs: Long = 0L,
    val isActive: Boolean = true,
    val createdAt: Long
)
