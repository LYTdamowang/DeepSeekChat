package com.deepseekchat.util.rag

import android.content.Context
import android.net.Uri
import android.util.Base64
import com.deepseekchat.data.local.entity.KbChunkEntity
import com.deepseekchat.data.local.entity.KbDocumentEntity
import com.deepseekchat.data.local.entity.KnowledgeBaseEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class KbBackupPayload(
    val formatVersion: Int = 1,
    val knowledgeBase: KbBackupMeta,
    val documents: List<KbBackupDoc>,
    val chunks: List<KbBackupChunk>
)

@Serializable
data class KbBackupMeta(
    val id: String,
    val name: String,
    val description: String,
    val createdAt: Long,
    val updatedAt: Long
)

@Serializable
data class KbBackupDoc(
    val id: String,
    val fileName: String,
    val mimeType: String,
    val chunkCount: Int,
    val charCount: Int,
    val hasEmbeddings: Boolean,
    val createdAt: Long
)

@Serializable
data class KbBackupChunk(
    val docId: String,
    val chunkIndex: Int,
    val sourceName: String,
    val pageNumber: Int? = null,
    val content: String,
    val tokenizedText: String,
    val embeddingBase64: String? = null
)

data class ParsedKbBackup(
    val knowledgeBase: KnowledgeBaseEntity,
    val documents: List<KbDocumentEntity>,
    val chunks: List<KbChunkEntity>
)

@Singleton
class KnowledgeBackupManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun exportToZip(
        kb: KnowledgeBaseEntity,
        documents: List<KbDocumentEntity>,
        chunks: List<KbChunkEntity>,
        uri: Uri
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = KbBackupPayload(
                knowledgeBase = KbBackupMeta(
                    id = kb.id,
                    name = kb.name,
                    description = kb.description,
                    createdAt = kb.createdAt,
                    updatedAt = kb.updatedAt
                ),
                documents = documents.map { doc ->
                    KbBackupDoc(
                        id = doc.id,
                        fileName = doc.fileName,
                        mimeType = doc.mimeType,
                        chunkCount = doc.chunkCount,
                        charCount = doc.charCount,
                        hasEmbeddings = doc.hasEmbeddings,
                        createdAt = doc.createdAt
                    )
                },
                chunks = chunks.map { chunk ->
                    KbBackupChunk(
                        docId = chunk.docId,
                        chunkIndex = chunk.chunkIndex,
                        sourceName = chunk.sourceName,
                        pageNumber = chunk.pageNumber,
                        content = chunk.content,
                        tokenizedText = chunk.tokenizedText,
                        embeddingBase64 = chunk.embeddingBlob?.let {
                            Base64.encodeToString(it, Base64.NO_WRAP)
                        }
                    )
                }
            )
            context.contentResolver.openOutputStream(uri)?.use { out ->
                ZipOutputStream(out.buffered()).use { zip ->
                    zip.putNextEntry(ZipEntry("knowledge_base.json"))
                    OutputStreamWriter(zip, Charsets.UTF_8).also { writer ->
                        writer.write(json.encodeToString(payload))
                        writer.flush()
                    }
                    zip.closeEntry()
                }
            } ?: throw IllegalStateException("无法打开导出文件")
        }
    }

    suspend fun importFromZip(uri: Uri): Result<ParsedKbBackup> = withContext(Dispatchers.IO) {
        runCatching {
            var jsonText: String? = null
            context.contentResolver.openInputStream(uri)?.use { input ->
                ZipInputStream(input.buffered()).use { zip ->
                    var entry = zip.nextEntry
                    while (entry != null) {
                        if (entry.name == "knowledge_base.json") {
                            jsonText = InputStreamReader(zip, Charsets.UTF_8).readText()
                            break
                        }
                        zip.closeEntry()
                        entry = zip.nextEntry
                    }
                }
            } ?: throw IllegalStateException("无法打开导入文件")

            val raw = jsonText ?: throw IllegalStateException("备份文件格式无效，缺少 knowledge_base.json")
            val payload = json.decodeFromString<KbBackupPayload>(raw)
            val newKbId = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            val docIdMap = payload.documents.associate { it.id to UUID.randomUUID().toString() }

            val kb = KnowledgeBaseEntity(
                id = newKbId,
                name = payload.knowledgeBase.name,
                description = payload.knowledgeBase.description,
                createdAt = payload.knowledgeBase.createdAt,
                updatedAt = now
            )
            val docs = payload.documents.map { doc ->
                KbDocumentEntity(
                    id = docIdMap[doc.id] ?: UUID.randomUUID().toString(),
                    kbId = newKbId,
                    fileName = doc.fileName,
                    mimeType = doc.mimeType,
                    chunkCount = doc.chunkCount,
                    charCount = doc.charCount,
                    hasEmbeddings = doc.hasEmbeddings,
                    createdAt = doc.createdAt
                )
            }
            val chunks = payload.chunks.mapNotNull { chunk ->
                val mappedDocId = docIdMap[chunk.docId] ?: return@mapNotNull null
                KbChunkEntity(
                    rowid = 0,
                    kbId = newKbId,
                    docId = mappedDocId,
                    chunkIndex = chunk.chunkIndex,
                    sourceName = chunk.sourceName,
                    pageNumber = chunk.pageNumber,
                    content = chunk.content,
                    tokenizedText = chunk.tokenizedText,
                    embeddingBlob = chunk.embeddingBase64?.let {
                        runCatching { Base64.decode(it, Base64.NO_WRAP) }.getOrNull()
                    }
                )
            }
            ParsedKbBackup(kb, docs, chunks)
        }
    }
}
