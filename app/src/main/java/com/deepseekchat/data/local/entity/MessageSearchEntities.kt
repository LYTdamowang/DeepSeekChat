package com.deepseekchat.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "message_search_entries",
    indices = [
        Index(value = ["nodeId"], unique = true),
        Index("conversationId")
    ]
)
data class MessageSearchEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "rowid")
    val rowid: Long = 0,
    val nodeId: String,
    val conversationId: String,
    val tokenizedText: String
)

@Fts4(contentEntity = MessageSearchEntity::class)
@Entity(tableName = "message_search_fts")
data class MessageSearchFtsEntity(
    val tokenizedText: String
)
