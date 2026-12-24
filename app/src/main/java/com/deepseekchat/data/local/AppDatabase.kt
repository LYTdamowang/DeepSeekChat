package com.deepseekchat.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.deepseekchat.data.local.dao.AgentStepDao
import com.deepseekchat.data.local.dao.ConversationDao
import com.deepseekchat.data.local.dao.KnowledgeDao
import com.deepseekchat.data.local.dao.MemoryDao
import com.deepseekchat.data.local.dao.MessageDao
import com.deepseekchat.data.local.entity.AgentStepEntity
import com.deepseekchat.data.local.entity.ConversationEntity
import com.deepseekchat.data.local.entity.KbChunkEntity
import com.deepseekchat.data.local.entity.KbChunkFtsEntity
import com.deepseekchat.data.local.entity.KbDocumentEntity
import com.deepseekchat.data.local.entity.KnowledgeBaseEntity
import com.deepseekchat.data.local.entity.MemoryCardEntity
import com.deepseekchat.data.local.entity.MessageContentEntity
import com.deepseekchat.data.local.entity.MessageEntity
import com.deepseekchat.data.local.entity.MessageNodeEntity
import com.deepseekchat.data.local.entity.MessageSearchEntity
import com.deepseekchat.data.local.entity.MessageSearchFtsEntity
import com.deepseekchat.data.local.entity.NodeArtifactEntity

@Database(
    entities = [
        ConversationEntity::class,
        MessageNodeEntity::class,
        MessageContentEntity::class,
        NodeArtifactEntity::class,
        KnowledgeBaseEntity::class,
        KbDocumentEntity::class,
        KbChunkEntity::class,
        KbChunkFtsEntity::class,
        MemoryCardEntity::class,
        MessageSearchEntity::class,
        MessageSearchFtsEntity::class,
        AgentStepEntity::class
    ],
    version = 4,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun conversationDao(): ConversationDao
    abstract fun messageDao(): MessageDao
    abstract fun knowledgeDao(): KnowledgeDao
    abstract fun memoryDao(): MemoryDao
    abstract fun agentStepDao(): AgentStepDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE message_nodes ADD COLUMN model TEXT")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `knowledge_bases` (
                        `id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `description` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `kb_documents` (
                        `id` TEXT NOT NULL,
                        `kbId` TEXT NOT NULL,
                        `fileName` TEXT NOT NULL,
                        `mimeType` TEXT NOT NULL,
                        `chunkCount` INTEGER NOT NULL,
                        `charCount` INTEGER NOT NULL,
                        `hasEmbeddings` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`kbId`) REFERENCES `knowledge_bases`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_kb_documents_kbId` ON `kb_documents` (`kbId`)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `kb_chunks` (
                        `rowid` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `kbId` TEXT NOT NULL,
                        `docId` TEXT NOT NULL,
                        `chunkIndex` INTEGER NOT NULL,
                        `sourceName` TEXT NOT NULL,
                        `pageNumber` INTEGER,
                        `content` TEXT NOT NULL,
                        `tokenizedText` TEXT NOT NULL,
                        `embeddingBlob` BLOB,
                        FOREIGN KEY(`docId`) REFERENCES `kb_documents`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_kb_chunks_kbId` ON `kb_chunks` (`kbId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_kb_chunks_docId` ON `kb_chunks` (`docId`)")
                db.execSQL(
                    "CREATE VIRTUAL TABLE IF NOT EXISTS `kb_chunks_fts` USING FTS4(`tokenizedText` TEXT NOT NULL, content=`kb_chunks`)"
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_kb_chunks_fts_BEFORE_UPDATE BEFORE UPDATE ON `kb_chunks` BEGIN DELETE FROM `kb_chunks_fts` WHERE `docid`=OLD.`rowid`; END"
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_kb_chunks_fts_BEFORE_DELETE BEFORE DELETE ON `kb_chunks` BEGIN DELETE FROM `kb_chunks_fts` WHERE `docid`=OLD.`rowid`; END"
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_kb_chunks_fts_AFTER_UPDATE AFTER UPDATE ON `kb_chunks` BEGIN INSERT INTO `kb_chunks_fts`(`docid`, `tokenizedText`) VALUES (NEW.`rowid`, NEW.`tokenizedText`); END"
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_kb_chunks_fts_AFTER_INSERT AFTER INSERT ON `kb_chunks` BEGIN INSERT INTO `kb_chunks_fts`(`docid`, `tokenizedText`) VALUES (NEW.`rowid`, NEW.`tokenizedText`); END"
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `memory_cards` (
                        `id` TEXT NOT NULL,
                        `category` TEXT NOT NULL,
                        `content` TEXT NOT NULL,
                        `enabled` INTEGER NOT NULL,
                        `sourceConversationId` TEXT,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `message_search_entries` (
                        `rowid` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `nodeId` TEXT NOT NULL,
                        `conversationId` TEXT NOT NULL,
                        `tokenizedText` TEXT NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_message_search_entries_nodeId` ON `message_search_entries` (`nodeId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_message_search_entries_conversationId` ON `message_search_entries` (`conversationId`)")
                db.execSQL(
                    "CREATE VIRTUAL TABLE IF NOT EXISTS `message_search_fts` USING FTS4(`tokenizedText` TEXT NOT NULL, content=`message_search_entries`)"
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_message_search_fts_BEFORE_UPDATE BEFORE UPDATE ON `message_search_entries` BEGIN DELETE FROM `message_search_fts` WHERE `docid`=OLD.`rowid`; END"
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_message_search_fts_BEFORE_DELETE BEFORE DELETE ON `message_search_entries` BEGIN DELETE FROM `message_search_fts` WHERE `docid`=OLD.`rowid`; END"
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_message_search_fts_AFTER_UPDATE AFTER UPDATE ON `message_search_entries` BEGIN INSERT INTO `message_search_fts`(`docid`, `tokenizedText`) VALUES (NEW.`rowid`, NEW.`tokenizedText`); END"
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_message_search_fts_AFTER_INSERT AFTER INSERT ON `message_search_entries` BEGIN INSERT INTO `message_search_fts`(`docid`, `tokenizedText`) VALUES (NEW.`rowid`, NEW.`tokenizedText`); END"
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `agent_steps` (
                        `id` TEXT NOT NULL,
                        `messageId` TEXT NOT NULL,
                        `conversationId` TEXT NOT NULL,
                        `parentStepId` TEXT,
                        `branchIndex` INTEGER NOT NULL,
                        `stepIndex` INTEGER NOT NULL,
                        `stepType` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `toolName` TEXT,
                        `model` TEXT NOT NULL,
                        `inputSummary` TEXT NOT NULL,
                        `outputText` TEXT NOT NULL,
                        `structuredItemsJson` TEXT,
                        `status` TEXT NOT NULL,
                        `durationMs` INTEGER NOT NULL,
                        `isActive` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`messageId`) REFERENCES `message_nodes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_agent_steps_messageId` ON `agent_steps` (`messageId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_agent_steps_parentStepId` ON `agent_steps` (`parentStepId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_agent_steps_conversationId` ON `agent_steps` (`conversationId`)")
            }
        }
    }
}
