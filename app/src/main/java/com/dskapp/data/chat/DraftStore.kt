package com.dskapp.data.chat

import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class Draft(
    val text: String = "",
    val attachmentsJson: String = "[]"
)

@Serializable
data class PartialAnswer(
    val text: String,
    val reasoning: String? = null,
    val meta: String? = null,
    val startedAt: Long = 0,
    val messageId: Long? = null
)

/**
 * Best-effort draft storage.
 *
 * Two saves for the same thread can overlap with a stream update, so every file
 * operation is serialized and writes go through a temp file + rename.
 */
class DraftStore(private val dir: File) {

    private val mutex = Mutex()

    suspend fun saveDraft(conversationId: Long, draft: Draft) {
        io {
            mutex.withLock {
                val file = draftFile(conversationId)
                if (isEmpty(draft)) {
                    file.delete()
                } else {
                    writeAtomic(file, storeJson.encodeToString(Draft.serializer(), draft))
                }
            }
        }
    }

    suspend fun draft(conversationId: Long): Draft? = ioOrNull {
        mutex.withLock {
            readDraft(draftFile(conversationId))
        }
    }

    suspend fun savePartial(conversationId: Long, partial: PartialAnswer) {
        io {
            mutex.withLock {
                writeAtomic(
                    partialFile(conversationId),
                    storeJson.encodeToString(PartialAnswer.serializer(), partial)
                )
            }
        }
    }

    suspend fun partial(conversationId: Long): PartialAnswer? = ioOrNull {
        mutex.withLock {
            readPartial(partialFile(conversationId))
        }
    }

    suspend fun clearPartial(conversationId: Long) {
        io {
            mutex.withLock {
                partialFile(conversationId).delete()
            }
        }
    }

    suspend fun clear(conversationId: Long) {
        io {
            mutex.withLock {
                draftFile(conversationId).delete()
                partialFile(conversationId).delete()
            }
        }
    }

    private fun draftFile(conversationId: Long): File =
        File(dir, "draft-$conversationId.json")

    private fun partialFile(conversationId: Long): File =
        File(dir, "partial-$conversationId.json")

    private fun isEmpty(draft: Draft): Boolean {
        val attachments = draft.attachmentsJson.trim()
        return draft.text.isBlank() && (attachments.isEmpty() || attachments == "[]")
    }

    private fun readDraft(file: File): Draft? {
        if (!file.isFile) return null
        val text = runCatching { file.readText() }.getOrNull() ?: return null
        return runCatching {
            storeJson.decodeFromString(Draft.serializer(), text)
        }.getOrNull()
    }

    private fun readPartial(file: File): PartialAnswer? {
        if (!file.isFile) return null
        val text = runCatching { file.readText() }.getOrNull() ?: return null
        return runCatching {
            storeJson.decodeFromString(PartialAnswer.serializer(), text)
        }.getOrNull()
    }

    private fun writeAtomic(target: File, text: String) {
        runCatching {
            if (!dir.isDirectory) dir.mkdirs()
            val temp = File.createTempFile("draft-", ".tmp", dir)
            try {
                temp.writeText(text)
                if (!temp.renameTo(target)) {
                    // Windows does not replace an existing target with renameTo.
                    target.delete()
                    temp.renameTo(target)
                }
            } finally {
                temp.delete()
            }
        }
    }

    private suspend fun io(block: suspend () -> Unit) {
        try {
            withContext(Dispatchers.IO) { block() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Drafts are best-effort; failing to persist one must not stop chatting.
        }
    }

    private suspend fun <T> ioOrNull(block: suspend () -> T?): T? {
        return try {
            withContext(Dispatchers.IO) { block() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
}

private val storeJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}
