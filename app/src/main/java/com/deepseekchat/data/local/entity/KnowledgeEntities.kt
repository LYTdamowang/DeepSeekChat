package com.deepseekchat.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "knowledge_bases")
data class KnowledgeBaseEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String = "",
    val createdAt: Long,
    val updatedAt: Long
)

@Entity(
    tableName = "kb_documents",
    foreignKeys = [
        ForeignKey(
            entity = KnowledgeBaseEntity::class,
            parentColumns = ["id"],
            childColumns = ["kbId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("kbId")]
)
data class KbDocumentEntity(
    @PrimaryKey val id: String,
    val kbId: String,
    val fileName: String,
    val mimeType: String,
    val chunkCount: Int,
    val charCount: Int,
    val hasEmbeddings: Boolean = false,
    val createdAt: Long
)

@Entity(
    tableName = "kb_chunks",
    foreignKeys = [
        ForeignKey(
            entity = KbDocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["docId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("kbId"), Index("docId")]
)
data class KbChunkEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "rowid")
    val rowid: Long = 0,
    val kbId: String,
    val docId: String,
    val chunkIndex: Int,
    val sourceName: String,
    val pageNumber: Int? = null,
    val content: String,
    val tokenizedText: String,
    val embeddingBlob: ByteArray? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is KbChunkEntity) return false
        return rowid == other.rowid &&
            kbId == other.kbId &&
            docId == other.docId &&
            chunkIndex == other.chunkIndex &&
            sourceName == other.sourceName &&
            pageNumber == other.pageNumber &&
            content == other.content &&
            tokenizedText == other.tokenizedText &&
            (embeddingBlob contentEquals other.embeddingBlob)
    }

    override fun hashCode(): Int {
        var result = rowid.hashCode()
        result = 31 * result + kbId.hashCode()
        result = 31 * result + docId.hashCode()
        result = 31 * result + chunkIndex
        result = 31 * result + sourceName.hashCode()
        result = 31 * result + (pageNumber ?: 0)
        result = 31 * result + content.hashCode()
        result = 31 * result + tokenizedText.hashCode()
        result = 31 * result + (embeddingBlob?.contentHashCode() ?: 0)
        return result
    }
}

@Fts4(contentEntity = KbChunkEntity::class)
@Entity(tableName = "kb_chunks_fts")
data class KbChunkFtsEntity(
    val tokenizedText: String
)
