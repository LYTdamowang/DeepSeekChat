package com.deepseekchat.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.deepseekchat.data.local.entity.KbChunkEntity
import com.deepseekchat.data.local.entity.KbDocumentEntity
import com.deepseekchat.data.local.entity.KnowledgeBaseEntity
import kotlinx.coroutines.flow.Flow

data class KnowledgeBaseSummaryRow(
    val id: String,
    val name: String,
    val description: String,
    val createdAt: Long,
    val updatedAt: Long,
    val documentCount: Int,
    val chunkCount: Int
)

@Dao
interface KnowledgeDao {

    @Query(
        """
        SELECT kb.id, kb.name, kb.description, kb.createdAt, kb.updatedAt,
               COUNT(DISTINCT d.id) AS documentCount,
               COALESCE(SUM(d.chunkCount), 0) AS chunkCount
        FROM knowledge_bases kb
        LEFT JOIN kb_documents d ON d.kbId = kb.id
        GROUP BY kb.id
        ORDER BY kb.updatedAt DESC
        """
    )
    fun observeKnowledgeBases(): Flow<List<KnowledgeBaseSummaryRow>>

    @Query("SELECT * FROM knowledge_bases ORDER BY updatedAt DESC")
    suspend fun getAllKnowledgeBasesOnce(): List<KnowledgeBaseEntity>

    @Query("SELECT * FROM knowledge_bases WHERE id = :kbId LIMIT 1")
    suspend fun getKnowledgeBaseById(kbId: String): KnowledgeBaseEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertKnowledgeBase(kb: KnowledgeBaseEntity)

    @Update
    suspend fun updateKnowledgeBase(kb: KnowledgeBaseEntity)

    @Query("UPDATE knowledge_bases SET updatedAt = :updatedAt WHERE id = :kbId")
    suspend fun touchKnowledgeBase(kbId: String, updatedAt: Long)

    @Query("DELETE FROM knowledge_bases WHERE id = :kbId")
    suspend fun deleteKnowledgeBaseById(kbId: String)

    @Query("SELECT * FROM kb_documents WHERE kbId = :kbId ORDER BY createdAt DESC")
    fun observeDocuments(kbId: String): Flow<List<KbDocumentEntity>>

    @Query("SELECT * FROM kb_documents WHERE kbId = :kbId ORDER BY createdAt DESC")
    suspend fun getDocumentsOnce(kbId: String): List<KbDocumentEntity>

    @Query("SELECT * FROM kb_documents WHERE id = :docId LIMIT 1")
    suspend fun getDocumentById(docId: String): KbDocumentEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDocument(doc: KbDocumentEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDocuments(docs: List<KbDocumentEntity>)

    @Query("UPDATE kb_documents SET hasEmbeddings = :hasEmbeddings WHERE id = :docId")
    suspend fun updateDocumentHasEmbeddings(docId: String, hasEmbeddings: Boolean)

    @Query("DELETE FROM kb_documents WHERE id = :docId")
    suspend fun deleteDocumentById(docId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChunks(chunks: List<KbChunkEntity>)

    @Query("SELECT * FROM kb_chunks WHERE kbId IN (:kbIds)")
    suspend fun getChunksForKnowledgeBases(kbIds: List<String>): List<KbChunkEntity>

    @Query("SELECT * FROM kb_chunks WHERE kbId = :kbId ORDER BY docId ASC, chunkIndex ASC")
    suspend fun getChunksForKnowledgeBase(kbId: String): List<KbChunkEntity>

    @Query("SELECT * FROM kb_chunks WHERE docId = :docId ORDER BY chunkIndex ASC")
    suspend fun getChunksForDocument(docId: String): List<KbChunkEntity>

    @Query("SELECT * FROM kb_chunks WHERE docId = :docId AND chunkIndex BETWEEN :minIndex AND :maxIndex ORDER BY chunkIndex ASC")
    suspend fun getNeighborChunks(docId: String, minIndex: Int, maxIndex: Int): List<KbChunkEntity>

    @Query("UPDATE kb_chunks SET embeddingBlob = :embeddingBlob WHERE rowid = :rowid")
    suspend fun updateChunkEmbedding(rowid: Long, embeddingBlob: ByteArray?)

    @Query(
        """
        SELECT c.*
        FROM kb_chunks c
        JOIN kb_chunks_fts f ON c.rowid = f.docid
        WHERE kb_chunks_fts MATCH :ftsQuery
          AND c.kbId IN (:kbIds)
        LIMIT :limit
        """
    )
    suspend fun searchChunksFts(
        kbIds: List<String>,
        ftsQuery: String,
        limit: Int
    ): List<KbChunkEntity>
}
