package com.deepseekchat.di

import android.content.Context
import androidx.room.Room
import com.deepseekchat.data.local.AppDatabase
import com.deepseekchat.data.local.dao.AgentStepDao
import com.deepseekchat.data.local.dao.ConversationDao
import com.deepseekchat.data.local.dao.KnowledgeDao
import com.deepseekchat.data.local.dao.MemoryDao
import com.deepseekchat.data.local.dao.MessageDao
import com.deepseekchat.util.ReasoningStorage
import com.deepseekchat.util.SecureKeyStore
import com.deepseekchat.util.SettingsManager
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): AppDatabase {
        return Room.databaseBuilder(
            context,
            AppDatabase::class.java,
            "deepseek_chat_tree.db"
        )
            .addMigrations(
                AppDatabase.MIGRATION_1_2,
                AppDatabase.MIGRATION_2_3,
                AppDatabase.MIGRATION_3_4
            )
            .setTransactionExecutor(java.util.concurrent.Executors.newSingleThreadExecutor())
            .setQueryExecutor(java.util.concurrent.Executors.newSingleThreadExecutor())
            .build()
    }

    @Provides
    fun provideConversationDao(db: AppDatabase): ConversationDao = db.conversationDao()

    @Provides
    fun provideMessageDao(db: AppDatabase): MessageDao = db.messageDao()

    @Provides
    fun provideKnowledgeDao(db: AppDatabase): KnowledgeDao = db.knowledgeDao()

    @Provides
    fun provideMemoryDao(db: AppDatabase): MemoryDao = db.memoryDao()

    @Provides
    fun provideAgentStepDao(db: AppDatabase): AgentStepDao = db.agentStepDao()

    @Provides
    @Singleton
    fun provideSettingsManager(
        @ApplicationContext context: Context,
        secureKeyStore: SecureKeyStore
    ): SettingsManager {
        return SettingsManager(context, secureKeyStore)
    }

    @Provides
    @Singleton
    fun provideReasoningStorage(@ApplicationContext context: Context): ReasoningStorage {
        return ReasoningStorage(context)
    }
}
