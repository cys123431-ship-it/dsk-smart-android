package com.dskapp.data.chat

import android.content.Context
import com.dskapp.data.attachment.AttachmentStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf

/** Repository over [ChatDao]; keeps ViewModels free of SQL details. */
class ChatRepository(private val dao: ChatDao, private val drafts: DraftStore? = null) {

    fun observeConversations(): Flow<List<ConversationEntity>> = dao.observeConversations()

    fun observeConversation(id: Long): Flow<ConversationEntity?> = dao.observeConversation(id)

    fun observeMessages(conversationId: Long): Flow<List<MessageEntity>> =
        dao.observeMessages(conversationId)

    suspend fun conversation(id: Long): ConversationEntity? = dao.getConversation(id)

    suspend fun messages(conversationId: Long): List<MessageEntity> =
        dao.getMessages(conversationId)

    /** Creates an empty thread; the title is replaced by the first user message. */
    suspend fun createConversation(title: String = NEW_CONVERSATION_TITLE): Long {
        val now = System.currentTimeMillis()
        return dao.insertConversation(
            ConversationEntity(title = title, createdAt = now, updatedAt = now)
        )
    }

    suspend fun appendMessage(
        conversationId: Long,
        role: String,
        content: String,
        attachmentsJson: String = "[]",
        isError: Boolean = false,
        promptTokens: Int? = null,
        completionTokens: Int? = null,
        reasoning: String? = null,
        meta: String? = null
    ): Long {
        val now = System.currentTimeMillis()
        val id = dao.insertMessage(
            MessageEntity(
                conversationId = conversationId,
                role = role,
                content = content,
                createdAt = now,
                attachmentsJson = attachmentsJson,
                isError = isError,
                promptTokens = promptTokens,
                completionTokens = completionTokens,
                reasoning = reasoning?.takeIf { it.isNotBlank() },
                meta = meta
            )
        )
        dao.touchConversation(conversationId, now)
        return id
    }

    /** Replaces a stored answer with its continued version; false when it was deleted meanwhile. */
    suspend fun updateAnswer(
        messageId: Long,
        content: String,
        promptTokens: Int?,
        completionTokens: Int?,
        reasoning: String?,
        meta: String?
    ): Boolean = dao.updateAnswer(
        messageId, content, promptTokens, completionTokens, reasoning?.takeIf { it.isNotBlank() }, meta
    ) > 0

    /** Request options of one thread; the defaults are stored as null. */
    suspend fun setOptions(conversationId: Long, options: ConversationOptions) =
        dao.setOptions(conversationId, options.takeUnless { it.isDefault }?.encode())

    /**
     * Removes [fromMessageId] and every later message of the thread (edit / regenerate).
     * Attachment files go too, except paths in [keepPaths] (an edited message re-sends its
     * own photos). A summary that covered removed messages is dropped so it is rebuilt.
     */
    suspend fun truncateFrom(
        conversationId: Long,
        fromMessageId: Long,
        keepPaths: Set<String> = emptySet()
    ) {
        // Rows first, atomically; files only after the database agrees they are gone.
        val removed = dao.truncateThread(conversationId, fromMessageId)
        AttachmentStore.deleteAll(
            removed.flatMap { AttachmentCodec.decode(it.attachmentsJson) }
                .filterNot { it.localPath in keepPaths }
        )
    }

    suspend fun renameConversation(id: Long, title: String) {
        dao.renameConversation(id, title, System.currentTimeMillis())
    }

    suspend fun setPinned(id: Long, pinned: Boolean) = dao.setPinned(id, pinned)

    suspend fun setBookmarked(messageId: Long, bookmarked: Boolean) = dao.setBookmarked(messageId, bookmarked)

    fun observeBookmarks(): Flow<List<BookmarkItem>> = dao.observeBookmarks()

    suspend fun setFolder(id: Long, folder: String?) = dao.setFolder(id, folder?.trim()?.takeIf { it.isNotEmpty() })

    /** Renames a folder; null takes its threads out of it. */
    suspend fun renameFolder(from: String, to: String?) = dao.renameFolder(from, to?.trim()?.takeIf { it.isNotEmpty() })

    /** A new thread with everything up to [lastMessageId]; the original stays as it is. */
    suspend fun branch(context: Context, conversationId: Long, lastMessageId: Long): Long? {
        val original = dao.getConversation(conversationId) ?: return null
        val copies = dao.getMessages(conversationId).filter { it.id <= lastMessageId && !it.isError }.map { message ->
            val files = AttachmentCodec.decode(message.attachmentsJson).mapNotNull { AttachmentStore.copy(context, it) }
            message.copy(attachmentsJson = AttachmentCodec.encode(files), isBookmarked = false)
        }
        val now = System.currentTimeMillis()
        return dao.insertThread(
            original.copy(title = "↳ " + original.title.removePrefix("↳ "), createdAt = now, updatedAt = now, isPinned = false, summary = null, summaryUpToId = null),
            copies
        )
    }

    /** The summary may hold what was just taken out of the context; it is written again when needed. */
    suspend fun dropSummary(conversationId: Long) = dao.setSummary(conversationId, "", 0L)

    suspend fun setMessagePinned(messageId: Long, pinned: Boolean) = dao.setMessagePinned(messageId, pinned)

    suspend fun setExcluded(messageId: Long, excluded: Boolean) = dao.setExcluded(messageId, excluded)

    suspend fun setModel(id: Long, model: String?) = dao.setModel(id, model?.takeIf { it.isNotBlank() })

    suspend fun setSummary(id: Long, summary: String, upToId: Long) = dao.setSummary(id, summary, upToId)

    /**
     * Deletes the thread (messages cascade) and the attachment files its messages point to,
     * which would otherwise stay in app storage forever. If that was the last thread, a fresh
     * one is created so the chat screen always has a valid conversation to write into.
     */
    suspend fun deleteConversation(id: Long) {
        val attachments = dao.getMessages(id).flatMap { AttachmentCodec.decode(it.attachmentsJson) }
        dao.deleteConversation(id)
        AttachmentStore.deleteAll(attachments)
        drafts?.let { store ->
            store.draft(id)?.let { AttachmentStore.deleteAll(AttachmentCodec.decode(it.attachmentsJson)) }
            store.clear(id)
        }
        if (dao.countConversations() == 0) createConversation()
    }

    suspend fun ensureWelcomeConversation() {
        if (dao.countConversations() == 0) {
            createConversation(WELCOME_TITLE)
        }
    }

    /** Live search over titles and message bodies. Blank queries return nothing. */
    /** Threads that hold every word of [query], in the title or in any message. */
    fun search(query: String): Flow<List<ConversationEntity>> {
        val words = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.distinct().take(6)
        if (words.isEmpty()) return flowOf(emptyList())
        return combine(words.map { dao.searchConversations(escapeLikePattern(it)) }) { found ->
            found.first().filter { thread -> found.all { list -> list.any { it.id == thread.id } } }
        }
    }

    /** The place in the thread where [query], or else one of its words, appears; null when only the title matches. */
    suspend fun snippet(conversationId: Long, query: String): String? {
        val trimmed = query.trim()
        for (part in listOf(trimmed) + trimmed.split(Regex("\\s+"))) {
            if (part.isEmpty()) continue
            val text = dao.findSnippet(conversationId, escapeLikePattern(part)) ?: continue
            val at = text.indexOf(part, ignoreCase = true).coerceAtLeast(0)
            return (if (at > 40) "…" else "") + text.substring((at - 40).coerceAtLeast(0), (at + 120).coerceAtMost(text.length)).replace(Regex("\\s+"), " ")
        }
        return null
    }

    // ---------------------------------------------------------------- backup support

    suspend fun allConversations(): List<ConversationEntity> = dao.getAllConversations()

    /** Inserts restored threads with fresh ids: all of them or, when one fails, none. */
    suspend fun insertRestored(threads: List<Pair<ConversationEntity, List<MessageEntity>>>) =
        dao.insertThreads(threads.map { (conversation, messages) -> conversation.copy(id = 0L, summary = null, summaryUpToId = null) to messages })

    companion object Factory {
        const val NEW_CONVERSATION_TITLE = "새 대화"
        private const val WELCOME_TITLE = "DSK 스마트 시작하기"

        fun openDatabase(context: Context): ChatDatabase =
            androidx.room.Room.databaseBuilder(
                context.applicationContext,
                ChatDatabase::class.java,
                ChatDatabase.NAME
            ).addMigrations(
                ChatDatabase.MIGRATION_1_2,
                ChatDatabase.MIGRATION_2_3,
                ChatDatabase.MIGRATION_3_4,
                ChatDatabase.MIGRATION_4_5
            ).build()
    }
}
