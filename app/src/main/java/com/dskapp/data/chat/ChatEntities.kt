package com.dskapp.data.chat

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.dskapp.data.library.LibraryDao
import com.dskapp.data.library.LibraryItem
import com.dskapp.data.usage.UsageDao
import com.dskapp.data.usage.UsageEntry
import com.dskapp.data.work.WorkDao
import com.dskapp.data.work.WorkItem
import kotlinx.coroutines.flow.Flow

/** One chat thread shown in the drawer / tablet list, exactly like ChatGPT's history. */
@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    val isPinned: Boolean = false,
    /** Model for this thread only; null means the default model from Settings. */
    val model: String? = null,
    /** Running summary of the messages up to [summaryUpToId], sent instead of them. */
    val summary: String? = null,
    val summaryUpToId: Long? = null,
    /** [ConversationOptions] as JSON; null means the app defaults. */
    val options: String? = null,
    /** Folder name; null is "no folder". */
    val folder: String? = null
)

/**
 * A single message. [attachmentsJson] holds the attachments as a JSON array of
 * {kind, path, name, mime} so thumbnails survive app restarts without bloating the row with base64.
 * Token counts are filled for assistant answers when the server reports usage.
 */
@Entity(
    tableName = "messages",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversationId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("conversationId")]
)
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val conversationId: Long,
    val role: String,          // "user" | "assistant"
    val content: String,
    val createdAt: Long,
    val attachmentsJson: String = "[]",
    val isError: Boolean = false,
    val promptTokens: Int? = null,
    val completionTokens: Int? = null,
    /** The model's thinking, kept apart from the answer and never sent back to the model. */
    val reasoning: String? = null,
    @ColumnInfo(defaultValue = "0") val isBookmarked: Boolean = false,
    /** [AnswerMeta] as JSON: how the answer ended, time, cost. Null for older answers. */
    val meta: String? = null,
    /** Kept word for word even when older messages are folded into the summary. */
    @ColumnInfo(defaultValue = "0") val isPinned: Boolean = false,
    /** Shown but never sent to the model. */
    @ColumnInfo(defaultValue = "0") val isExcluded: Boolean = false
)

/** A starred answer with the title of its thread, for the 즐겨찾기 screen. */
data class BookmarkItem(
    val messageId: Long,
    val conversationId: Long,
    val conversationTitle: String,
    val content: String,
    val createdAt: Long
)

@Dao
interface ChatDao {

    @Query("SELECT * FROM conversations ORDER BY isPinned DESC, updatedAt DESC")
    fun observeConversations(): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations WHERE id = :id")
    fun observeConversation(id: Long): Flow<ConversationEntity?>

    @Query("SELECT * FROM conversations WHERE id = :id")
    suspend fun getConversation(id: Long): ConversationEntity?

    @Query("SELECT * FROM conversations ORDER BY id ASC")
    suspend fun getAllConversations(): List<ConversationEntity>

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY id ASC")
    fun observeMessages(conversationId: Long): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY id ASC")
    suspend fun getMessages(conversationId: Long): List<MessageEntity>

    /** Ids grow with time inside a thread, so "from this id on" is "this message and later". */
    @Query("SELECT * FROM messages WHERE conversationId = :conversationId AND id >= :fromId")
    suspend fun getMessagesFrom(conversationId: Long, fromId: Long): List<MessageEntity>

    /** Rewrites a stored answer in place, e.g. when it is continued after a cut-off. */
    @Query(
        "UPDATE messages SET content = :content, promptTokens = :promptTokens, " +
            "completionTokens = :completionTokens, reasoning = :reasoning, meta = :meta WHERE id = :id"
    )
    suspend fun updateAnswer(
        id: Long,
        content: String,
        promptTokens: Int?,
        completionTokens: Int?,
        reasoning: String?,
        meta: String?
    ): Int

    @Query("UPDATE conversations SET options = :options WHERE id = :id")
    suspend fun setOptions(id: Long, options: String?)

    @Query("DELETE FROM messages WHERE conversationId = :conversationId AND id >= :fromId")
    suspend fun deleteMessagesFrom(conversationId: Long, fromId: Long)

    /**
     * Removes [fromId] and every later message of the thread and returns what was removed.
     * One transaction: reading the rows and deleting them as two separate statements could
     * delete a message that was stored in between without ever returning it (its attachment
     * files would then stay on disk forever), and a crash between the delete and the summary
     * reset would leave a summary that describes messages which no longer exist.
     */
    @Transaction
    suspend fun truncateThread(conversationId: Long, fromId: Long): List<MessageEntity> {
        val removed = getMessagesFrom(conversationId, fromId)
        deleteMessagesFrom(conversationId, fromId)
        val upTo = getConversation(conversationId)?.summaryUpToId
        if (upTo != null && upTo >= fromId) setSummary(conversationId, null, null)
        return removed
    }

    /** Inserts a thread and its messages together, so a failed restore leaves no empty thread. */
    @Transaction
    suspend fun insertThread(conversation: ConversationEntity, messages: List<MessageEntity>): Long {
        val newId = insertConversation(conversation.copy(id = 0L))
        insertMessages(messages.map { it.copy(id = 0L, conversationId = newId) })
        return newId
    }

    /** All threads of a backup or none of them. */
    @Transaction
    suspend fun insertThreads(threads: List<Pair<ConversationEntity, List<MessageEntity>>>) = threads.forEach { (conversation, messages) ->
        insertThread(conversation, messages)
    }

    @Insert
    suspend fun insertConversation(conversation: ConversationEntity): Long

    @Insert
    suspend fun insertMessage(message: MessageEntity): Long

    @Insert
    suspend fun insertMessages(messages: List<MessageEntity>)

    @Query("UPDATE conversations SET updatedAt = :updatedAt WHERE id = :id")
    suspend fun touchConversation(id: Long, updatedAt: Long)

    @Query("UPDATE conversations SET title = :title, updatedAt = :updatedAt WHERE id = :id")
    suspend fun renameConversation(id: Long, title: String, updatedAt: Long)

    @Query("UPDATE conversations SET isPinned = :pinned WHERE id = :id")
    suspend fun setPinned(id: Long, pinned: Boolean)

    @Query("UPDATE conversations SET model = :model WHERE id = :id")
    suspend fun setModel(id: Long, model: String?)

    @Query("UPDATE conversations SET summary = :summary, summaryUpToId = :upToId WHERE id = :id")
    suspend fun setSummary(id: Long, summary: String?, upToId: Long?)

    @Query("UPDATE conversations SET folder = :folder WHERE id = :id")
    suspend fun setFolder(id: Long, folder: String?)

    @Query("UPDATE conversations SET folder = :to WHERE folder = :from")
    suspend fun renameFolder(from: String, to: String?)

    @Query("UPDATE messages SET isPinned = :pinned WHERE id = :id")
    suspend fun setMessagePinned(id: Long, pinned: Boolean)

    @Query("UPDATE messages SET isExcluded = :excluded WHERE id = :id")
    suspend fun setExcluded(id: Long, excluded: Boolean)

    @Query("DELETE FROM conversations WHERE id = :id")
    suspend fun deleteConversation(id: Long)

    @Query("UPDATE messages SET isBookmarked = :bookmarked WHERE id = :id")
    suspend fun setBookmarked(id: Long, bookmarked: Boolean)

    @Query(
        """
        SELECT m.id AS messageId, m.conversationId AS conversationId, c.title AS conversationTitle,
               m.content AS content, m.createdAt AS createdAt
        FROM messages m JOIN conversations c ON c.id = m.conversationId
        WHERE m.isBookmarked = 1
        ORDER BY m.createdAt DESC
        """
    )
    fun observeBookmarks(): Flow<List<BookmarkItem>>

    @Query("SELECT COUNT(*) FROM conversations")
    suspend fun countConversations(): Int

    /**
     * Full history search over both the thread title and every message body.
     * A LIKE scan is fine at this data size (personal chat history) and needs no schema
     * migration, unlike FTS which would require a new virtual table plus a rebuild.
     */
    @Query(
        """
        SELECT * FROM conversations
        WHERE title LIKE '%' || :query || '%' ESCAPE '\'
           OR id IN (
               SELECT conversationId FROM messages
               WHERE content LIKE '%' || :query || '%' ESCAPE '\'
           )
        ORDER BY isPinned DESC, updatedAt DESC
        """
    )
    fun searchConversations(query: String): Flow<List<ConversationEntity>>

    /** Returns the first matching message body per conversation, for the result snippet. */
    @Query(
        """
        SELECT content FROM messages
        WHERE conversationId = :conversationId AND content LIKE '%' || :query || '%' ESCAPE '\'
        ORDER BY createdAt ASC LIMIT 1
        """
    )
    suspend fun findSnippet(conversationId: Long, query: String): String?
}

@Database(
    entities = [
        ConversationEntity::class, MessageEntity::class,
        UsageEntry::class, LibraryItem::class, WorkItem::class
    ],
    version = 5,
    exportSchema = true
)
abstract class ChatDatabase : RoomDatabase() {
    abstract fun chatDao(): ChatDao
    abstract fun usageDao(): UsageDao
    abstract fun libraryDao(): LibraryDao
    abstract fun workDao(): WorkDao

    companion object {
        const val NAME = "dsk_chat.db"

        /** v2: per-thread model, running summary, token usage per answer. All nullable. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE conversations ADD COLUMN model TEXT")
                db.execSQL("ALTER TABLE conversations ADD COLUMN summary TEXT")
                db.execSQL("ALTER TABLE conversations ADD COLUMN summaryUpToId INTEGER")
                db.execSQL("ALTER TABLE messages ADD COLUMN promptTokens INTEGER")
                db.execSQL("ALTER TABLE messages ADD COLUMN completionTokens INTEGER")
            }
        }

        /** v3: reasoning text and the bookmark flag on messages. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN reasoning TEXT")
                db.execSQL("ALTER TABLE messages ADD COLUMN isBookmarked INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v4: answer diagnostics and per-thread request options. Both nullable. */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN meta TEXT")
                db.execSQL("ALTER TABLE conversations ADD COLUMN options TEXT")
            }
        }

        /** v5: folders, pinned and excluded messages, usage log, file library, work queue. */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) = MIGRATION_4_5_SQL.forEach(db::execSQL)
        }

        internal val MIGRATION_4_5_SQL = listOf(
            "ALTER TABLE conversations ADD COLUMN folder TEXT",
            "ALTER TABLE messages ADD COLUMN isPinned INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE messages ADD COLUMN isExcluded INTEGER NOT NULL DEFAULT 0",
            "CREATE TABLE IF NOT EXISTS `usage_log` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`at` INTEGER NOT NULL, `model` TEXT NOT NULL, `feature` TEXT NOT NULL, " +
                "`promptTokens` INTEGER NOT NULL, `completionTokens` INTEGER NOT NULL, `costUsd` REAL, " +
                "`durationMs` INTEGER NOT NULL, `firstTokenMs` INTEGER, `ok` INTEGER NOT NULL, `error` TEXT)",
            "CREATE INDEX IF NOT EXISTS `index_usage_log_at` ON `usage_log` (`at`)",
            "CREATE TABLE IF NOT EXISTS `library` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`path` TEXT NOT NULL, `name` TEXT NOT NULL, `mime` TEXT NOT NULL, `kind` TEXT NOT NULL, " +
                "`sizeBytes` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `conversationId` INTEGER, " +
                "`source` TEXT NOT NULL, `model` TEXT, `prompt` TEXT)",
            "CREATE INDEX IF NOT EXISTS `index_library_createdAt` ON `library` (`createdAt`)",
            "CREATE TABLE IF NOT EXISTS `work` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`kind` TEXT NOT NULL, `title` TEXT NOT NULL, `state` TEXT NOT NULL, `payload` TEXT NOT NULL, " +
                "`done` INTEGER NOT NULL, `total` INTEGER NOT NULL, `status` TEXT, `createdAt` INTEGER NOT NULL, " +
                "`updatedAt` INTEGER NOT NULL, `workedMs` INTEGER NOT NULL, `conversationId` INTEGER, " +
                "`costUsd` REAL, `error` TEXT, `log` TEXT NOT NULL)",
            "CREATE INDEX IF NOT EXISTS `index_work_state` ON `work` (`state`)"
        )
    }
}
