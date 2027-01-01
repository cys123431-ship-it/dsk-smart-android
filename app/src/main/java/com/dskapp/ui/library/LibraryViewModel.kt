package com.dskapp.ui.library

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.dskapp.data.library.LibraryItem
import com.dskapp.data.library.LibraryKind
import com.dskapp.data.library.LibraryRepository
import com.dskapp.di.ServiceLocator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException

enum class LibrarySort(val label: String) {
    NEWEST("최신순"),
    NAME("이름순"),
    SIZE("크기순"),
}

/** Filtering, selection and file actions for the library screen. */
class LibraryViewModel(context: Context) : ViewModel() {
    private val appContext = context.applicationContext
    private val library = ServiceLocator.library(appContext)

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _kind = MutableStateFlow<LibraryKind?>(null)
    val kind: StateFlow<LibraryKind?> = _kind.asStateFlow()

    private val _sort = MutableStateFlow(LibrarySort.NEWEST)
    val sort: StateFlow<LibrarySort> = _sort.asStateFlow()

    private val _selected = MutableStateFlow<Set<Long>>(emptySet())
    val selected: StateFlow<Set<Long>> = _selected.asStateFlow()

    val items: StateFlow<List<LibraryItem>> = library.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val filteredItems: StateFlow<List<LibraryItem>> = combine(
        items,
        _query,
        _kind,
        _sort,
    ) { all, query, kind, sort ->
        val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        all.asSequence()
            .filter { kind == null || runCatching { LibraryKind.valueOf(it.kind) }.getOrNull() == kind }
            .filter { item ->
                words.all { word ->
                    item.name.lowercase().contains(word) || item.prompt.orEmpty().lowercase().contains(word)
                }
            }
            .sortedWith(
                when (sort) {
                    LibrarySort.NEWEST -> compareByDescending<LibraryItem> { it.createdAt }
                        .thenByDescending { it.id }
                    LibrarySort.NAME -> compareBy<LibraryItem, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
                        .thenByDescending { it.createdAt }
                    LibrarySort.SIZE -> compareByDescending<LibraryItem> { it.sizeBytes }
                        .thenByDescending { it.createdAt }
                },
            )
            .toList()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val counts: StateFlow<Map<LibraryKind?, Int>> = items
        .combine(_query) { all, query ->
            val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
            val matching = all.filter { item ->
                words.all { word ->
                    item.name.lowercase().contains(word) || item.prompt.orEmpty().lowercase().contains(word)
                }
            }
            buildMap {
                put(null, matching.size)
                LibraryKind.entries.forEach { kind ->
                    put(kind, matching.count { runCatching { LibraryKind.valueOf(it.kind) }.getOrNull() == kind })
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    private val _errors = Channel<String>(Channel.BUFFERED)
    val errors = _errors.receiveAsFlow()

    fun setQuery(value: String) {
        _query.value = value
    }

    fun setKind(value: LibraryKind?) {
        _kind.value = value
    }

    fun setSort(value: LibrarySort) {
        _sort.value = value
    }

    fun toggleSelection(id: Long) {
        _selected.updateSelection { if (id in this) this - id else this + id }
    }

    fun startSelection(id: Long) {
        _selected.updateSelection { this + id }
    }

    fun clearSelection() {
        _selected.value = emptySet()
    }

    fun selectAll() {
        _selected.value = filteredItems.value.mapTo(mutableSetOf()) { it.id }
    }

    fun deselectMissing() {
        _selected.value = _selected.value.let { ids ->
            val available = items.value.mapTo(mutableSetOf()) { it.id }
            ids.filterTo(mutableSetOf()) { it in available }
        }
    }

    fun share(items: List<LibraryItem>) {
        if (items.isEmpty()) return
        runCatching { library.share(items) }
            .onFailure { report(it, "파일을 공유하지 못했습니다.") }
    }

    fun open(item: LibraryItem) {
        if (!library.open(item)) reportMessage("이 파일을 열 수 있는 앱이 없습니다.")
    }

    fun rename(item: LibraryItem, name: String) = launchFileWork("이름을 바꾸지 못했습니다.") {
        library.rename(item, name.trim())
    }

    fun delete(items: List<LibraryItem>) = launchFileWork("파일을 삭제하지 못했습니다.") {
        items.forEach { library.delete(it) }
        _selected.value = emptySet()
    }

    fun saveText(item: LibraryItem, text: String) = launchFileWork("글을 저장하지 못했습니다.") {
        library.saveText(item, text)
    }

    fun zip(items: List<LibraryItem>, name: String) = launchFileWork("파일을 압축하지 못했습니다.") {
        if (items.isNotEmpty()) {
            library.zip(items, name.ifBlank { "library.zip" })
            _selected.value = emptySet()
        }
    }

    fun import(uris: List<Uri>) = viewModelScope.launch {
        if (uris.isEmpty()) return@launch
        try {
            val files = withContext(Dispatchers.IO) {
                uris.map { uri ->
                    val resolver = appContext.contentResolver
                    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { cursor ->
                            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
                        }
                        ?: uri.lastPathSegment?.substringAfterLast('/')
                        ?: "가져온 파일"
                    val mime = resolver.getType(uri) ?: "application/octet-stream"
                    Triple(uri, name, mime)
                }
            }
            var imported = 0
            var skipped = 0
            for ((uri, name, mime) in files) {
                val accepted = withContext(Dispatchers.IO) {
                    runCatching {
                        appContext.contentResolver.openInputStream(uri)?.use { input ->
                            library.import(LimitedInputStream(input), name, mime)
                        } != null
                    }.getOrElse { error ->
                        if (error is FileNotFoundException) false else throw error
                    }
                }
                if (accepted) imported++ else skipped++
            }
            reportMessage(
                when {
                    skipped == 0 -> "파일 ${imported}개를 가져왔습니다."
                    imported == 0 -> "200MB를 넘거나 읽을 수 없는 파일은 가져오지 않았습니다."
                    else -> "파일 ${imported}개를 가져왔고, ${skipped}개는 200MB를 넘거나 읽을 수 없어 걸러냈습니다."
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report(e, "파일을 가져오지 못했습니다.")
        }
    }

    fun copyTo(item: LibraryItem, target: Uri) = launchFileWork("기기에 저장하지 못했습니다.") {
        library.copyTo(item, target)
    }

    private fun launchFileWork(message: String, work: suspend () -> Unit) = viewModelScope.launch {
        try {
            work()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report(e, message)
        }
    }

    private fun report(error: Throwable, message: String) {
        val detail = error.message?.takeIf { it.isKoreanMessage() }
        _errors.trySend(if (detail == null) message else "$message\n$detail")
    }

    private fun reportMessage(message: String) {
        _errors.trySend(message)
    }

    private inline fun MutableStateFlow<Set<Long>>.updateSelection(change: Set<Long>.() -> Set<Long>) {
        value = value.change()
    }

    companion object {
        private const val MAX_IMPORT_BYTES = 200L * 1024L * 1024L

        fun factory(context: Context): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    require(modelClass.isAssignableFrom(LibraryViewModel::class.java))
                    return LibraryViewModel(context.applicationContext) as T
                }
            }

        /** Fails past the 200 MB limit, so that no cut-off file is stored as if it were whole. */
        private class LimitedInputStream(private val source: java.io.InputStream) : java.io.InputStream() {
            private var remaining = MAX_IMPORT_BYTES

            override fun read(): Int {
                if (remaining <= 0) return atLimit()
                val value = source.read()
                if (value >= 0) remaining--
                return value
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (length == 0) return 0
                if (remaining <= 0) return atLimit()
                val count = source.read(buffer, offset, minOf(length, remaining.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()))
                if (count > 0) remaining -= count
                return count
            }

            private fun atLimit(): Int {
                if (source.read() >= 0) throw FileNotFoundException("too large")
                return -1
            }

            override fun close() = source.close()
        }
    }
}

/** Korean repository messages are safe to show; technical exception text is not. */
private fun String.isKoreanMessage(): Boolean = any { it in '\uAC00'..'\uD7A3' }
