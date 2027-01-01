package com.dskapp.ui.video

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.dskapp.data.ai.Capability
import com.dskapp.data.library.LibraryItem
import com.dskapp.data.library.LibraryKind
import com.dskapp.data.video.VideoSpec
import com.dskapp.data.work.WorkItem
import com.dskapp.data.work.WorkPayload
import com.dskapp.di.ServiceLocator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class VideoStudioUiState(
    val importing: Boolean = false,
    val starting: Boolean = false,
    val message: String? = null,
    val startedWorkId: Long? = null,
    val savingId: Long? = null,
    val lengths: Map<Long, Double> = emptyMap(),
)

class VideoStudioViewModel(context: Context) : ViewModel() {
    private val appContext = context.applicationContext
    private val work = ServiceLocator.work(appContext)
    private val library = ServiceLocator.library(appContext)
    private val media = ServiceLocator.media(appContext)
    private val settings = ServiceLocator.settings(appContext)

    private val _state = MutableStateFlow(VideoStudioUiState())
    val state = _state.asStateFlow()
    val libraryItems = library.observeAll()
    val settingsState = settings.state

    fun modelFor(capability: Capability): String? = media.modelFor(capability)

    fun observeWork(id: Long): Flow<WorkItem?> = work.observe(id)

    fun importSources(
        uris: List<Uri>,
        allowedKinds: Set<LibraryKind>,
        subtitlesOnly: Boolean = false,
        onImported: (List<Long>) -> Unit,
    ) {
        if (uris.isEmpty() || _state.value.importing) return
        viewModelScope.launch {
            _state.update { it.copy(importing = true) }
            try {
                val imported = mutableListOf<LibraryItem>()
                var skipped = 0
                var failed = 0
                withContext(Dispatchers.IO) {
                    val resolver = appContext.contentResolver
                    uris.forEach { uri ->
                        try {
                            val name = resolver.query(uri, null, null, null, null)?.use { cursor ->
                                val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                                if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
                            } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "가져온 파일"
                            val mime = resolver.getType(uri)
                                ?: if (subtitlesOnly) "application/x-subrip" else "application/octet-stream"
                            val input = resolver.openInputStream(uri)
                                ?: error("파일을 열 수 없습니다.")
                            val item = input.use { library.import(it, name, mime) }
                            val accepted = if (subtitlesOnly) {
                                item.name.endsWith(".srt", ignoreCase = true)
                            } else {
                                LibraryKind.of(item.mime) in allowedKinds
                            }
                            if (accepted) {
                                imported += item
                            } else {
                                library.delete(item)
                                skipped += 1
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            failed += 1
                        }
                    }
                }
                onImported(imported.map(LibraryItem::id))
                val notes = mutableListOf<String>()
                if (imported.isNotEmpty()) notes += "파일 ${imported.size}개를 가져왔습니다."
                if (skipped > 0) notes += if (subtitlesOnly) {
                    "srt 자막 파일만 가져올 수 있습니다."
                } else {
                    "이 작업에 사용할 수 없는 파일은 제외했습니다."
                }
                if (failed > 0) notes += "가져오지 못한 파일이 있습니다. 파일을 확인해 주세요."
                _state.update {
                    it.copy(message = notes.joinToString(" ").ifBlank { null })
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showMessage("파일을 가져오지 못했습니다. 잠시 후 다시 시도해 주세요.")
            } finally {
                _state.update { it.copy(importing = false) }
            }
        }
    }

    fun loadLengths(ids: List<Long>) {
        val missing = ids.distinct().filterNot(_state.value.lengths::containsKey)
        if (missing.isEmpty()) return
        viewModelScope.launch {
            try {
                val measured = withContext(Dispatchers.IO) {
                    buildMap {
                        missing.forEach { id ->
                            val item = library.get(id) ?: return@forEach
                            val file = library.file(item)
                            if (!file.exists()) return@forEach
                            val retriever = MediaMetadataRetriever()
                            try {
                                retriever.setDataSource(file.absolutePath)
                                val milliseconds = retriever.extractMetadata(
                                    MediaMetadataRetriever.METADATA_KEY_DURATION
                                )?.toDoubleOrNull()
                                if (milliseconds != null && milliseconds > 0.0) {
                                    put(id, milliseconds / 1000.0)
                                }
                            } finally {
                                retriever.release()
                            }
                        }
                    }
                }
                _state.update { it.copy(lengths = it.lengths + measured) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showMessage("영상 길이를 읽지 못했습니다. 시간은 직접 고쳐 입력할 수 있습니다.")
            }
        }
    }

    fun start(spec: VideoSpec, title: String, conversationId: Long?) {
        if (_state.value.starting) return
        viewModelScope.launch {
            _state.update { it.copy(starting = true) }
            try {
                val id = withContext(Dispatchers.IO) {
                    work.add(
                        "video",
                        title,
                        WorkPayload(spec = spec.encode(), title = title),
                        conversationId,
                    )
                }
                _state.update { it.copy(startedWorkId = id) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showMessage("영상 작업을 시작하지 못했습니다. 다시 시도해 주세요.")
            } finally {
                _state.update { it.copy(starting = false) }
            }
        }
    }

    fun cancel(id: Long) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { work.cancel(id) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showMessage("작업을 멈추지 못했습니다. 다시 시도해 주세요.")
            }
        }
    }

    fun resume(id: Long) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { work.resume(id) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showMessage("작업을 다시 시작하지 못했습니다. 잠시 후 다시 시도해 주세요.")
            }
        }
    }

    suspend fun workFiles(ids: List<Long>): List<LibraryItem> = try {
        withContext(Dispatchers.IO) { ids.mapNotNull { library.get(it) } }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        showMessage("만든 파일을 불러오지 못했습니다. 파일 보관함에서 확인해 주세요.")
        emptyList()
    }

    fun save(item: LibraryItem, target: Uri) {
        if (_state.value.savingId != null) return
        viewModelScope.launch {
            _state.update { it.copy(savingId = item.id) }
            try {
                library.copyTo(item, target)
                showMessage("파일을 저장했습니다.")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showMessage("파일을 저장하지 못했습니다. 저장 위치를 확인하고 다시 시도해 주세요.")
            } finally {
                _state.update { it.copy(savingId = null) }
            }
        }
    }

    fun share(item: LibraryItem) {
        viewModelScope.launch {
            try {
                library.share(listOf(item))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showMessage("파일을 공유하지 못했습니다. 공유할 수 있는 앱을 확인해 주세요.")
            }
        }
    }

    fun showMessage(message: String) {
        _state.update { it.copy(message = message) }
    }

    fun consumeMessage() {
        _state.update { it.copy(message = null) }
    }

    fun consumeStarted() {
        _state.update { it.copy(startedWorkId = null) }
    }

    companion object {
        fun factory(context: Context): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    require(modelClass.isAssignableFrom(VideoStudioViewModel::class.java)) {
                        "Unknown ViewModel class"
                    }
                    @Suppress("UNCHECKED_CAST")
                    return VideoStudioViewModel(context.applicationContext) as T
                }
            }
    }
}
