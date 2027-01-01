package com.dskapp.data.tools

import com.dskapp.data.log.ErrorLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class ToolLogEntry(
    val time: Long,
    val source: String,
    val tool: String,
    val args: String,
    /** "성공", "실패", "거절" or "중단". */
    val outcome: String,
    val result: String,
    val durationMs: Long
)

/** The last tool calls of every conversation, newest first. Kept on this phone only. */
class ToolLog(private val file: File) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private val _entries = MutableStateFlow<List<ToolLogEntry>>(emptyList())
    val entries: StateFlow<List<ToolLogEntry>> = _entries.asStateFlow()

    @Volatile
    private var cleared = false

    /** Nothing is written before this has read the file, or the old entries would be lost. */
    private val loading = scope.launch {
        val stored = runCatching { json.decodeFromString(ListSerializer(ToolLogEntry.serializer()), file.readText()) }.getOrDefault(emptyList())
        if (!cleared) _entries.update { (it + stored).take(MAX_ENTRIES) }
    }

    fun add(entry: ToolLogEntry) {
        val short = entry.copy(
            args = ErrorLog.redact(entry.args).take(MAX_CHARS),
            result = ErrorLog.redact(entry.result).take(MAX_CHARS)
        )
        _entries.update { (listOf(short) + it).take(MAX_ENTRIES) }
        store()
    }

    fun clear() {
        cleared = true
        _entries.value = emptyList()
        store()
    }

    private fun store() {
        scope.launch {
            loading.join()
            lock.withLock {
                runCatching {
                    val temp = File(file.path + ".tmp")
                    temp.writeText(json.encodeToString(ListSerializer(ToolLogEntry.serializer()), _entries.value))
                    if (!temp.renameTo(file)) {
                        file.delete()
                        temp.renameTo(file)
                    }
                }.onFailure { ErrorLog.record("tools", "could not store the log: ${it.message}", it) }
            }
        }
    }

    private companion object {
        const val MAX_ENTRIES = 200
        const val MAX_CHARS = 4_000
    }
}
