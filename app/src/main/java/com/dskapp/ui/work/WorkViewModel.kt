package com.dskapp.ui.work

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.dskapp.data.library.LibraryItem
import com.dskapp.data.library.LibraryRepository
import com.dskapp.data.settings.SettingsRepository
import com.dskapp.data.work.WorkItem
import com.dskapp.data.work.WorkPayload
import com.dskapp.data.work.WorkRunner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Owns the selected job and turns repository failures into messages for the screen. */
class WorkViewModel(
    private val runner: WorkRunner,
    private val library: LibraryRepository,
    private val settings: SettingsRepository,
) : ViewModel() {
    private val _messages = MutableSharedFlow<String>()
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    val items: StateFlow<List<WorkItem>> = runner.observeAll()
        .catch {
            _messages.emit("작업 목록을 불러오지 못했습니다.")
            emit(emptyList())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    private val _selectedId = MutableStateFlow<Long?>(null)
    val selectedId: StateFlow<Long?> = _selectedId.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    val selected: StateFlow<WorkItem?> = _selectedId
        .flatMapLatest { id -> if (id == null) flowOf(null) else runner.observe(id) }
        .catch {
            _messages.emit("작업 정보를 불러오지 못했습니다.")
            emit(null)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)

    private val _parallel = MutableStateFlow(runner.parallel.coerceIn(1, 3))
    val parallel: StateFlow<Int> = _parallel.asStateFlow()

    private val _files = MutableStateFlow<List<LibraryItem>>(emptyList())
    val files: StateFlow<List<LibraryItem>> = _files.asStateFlow()
    private var filesJob: Job? = null

    fun select(id: Long) {
        _selectedId.value = id
    }

    fun closeDetail() {
        _selectedId.value = null
    }

    fun setParallel(value: Int) {
        val allowed = value.coerceIn(1, 3)
        runner.parallel = allowed
        _parallel.value = allowed
    }

    fun pause(id: Long) = perform("작업을 멈추지 못했습니다.") {
        runner.pause(id)
    }

    fun cancel(id: Long) = perform("작업을 취소하지 못했습니다.") {
        runner.cancel(id)
    }

    fun resume(id: Long, edited: WorkPayload? = null) =
        perform("작업을 이어서 진행하지 못했습니다.") {
            runner.resume(id, edited)
        }

    fun delete(id: Long) = perform(
        failure = "작업을 삭제하지 못했습니다.",
        after = { if (_selectedId.value == id) closeDetail() },
    ) {
        runner.delete(id)
    }

    fun loadFiles(ids: List<Long>) {
        filesJob?.cancel()
        _files.value = emptyList()
        if (ids.isEmpty()) return
        filesJob = viewModelScope.launch {
            try {
                _files.value = ids.mapNotNull { library.get(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _messages.emit("파일 정보를 불러오지 못했습니다.")
            }
        }
    }

    fun openFile(item: LibraryItem) {
        viewModelScope.launch {
            try {
                val opened = withContext(Dispatchers.IO) { library.open(item) }
                if (!opened) _messages.emit("이 파일을 열 수 있는 앱이 없습니다.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _messages.emit("파일을 열지 못했습니다.")
            }
        }
    }

    fun shareFile(item: LibraryItem) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { library.share(listOf(item)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _messages.emit("파일을 공유하지 못했습니다.")
            }
        }
    }

    private fun perform(
        failure: String,
        after: (() -> Unit)? = null,
        action: suspend () -> Unit,
    ) {
        viewModelScope.launch {
            try {
                action()
                after?.invoke()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _messages.emit(failure)
            }
        }
    }

    fun instruct(id: Long, text: String, onSaved: () -> Unit) =
        perform("지시를 덧붙이지 못했습니다.", after = onSaved) { runner.instruct(id, text) }

    fun runningSince(id: Long): Long? = runner.runningSince(id)

    companion object {
        fun factory(
            runner: WorkRunner,
            library: LibraryRepository,
            settings: SettingsRepository,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                if (modelClass.isAssignableFrom(WorkViewModel::class.java)) {
                    @Suppress("UNCHECKED_CAST")
                    return WorkViewModel(runner, library, settings) as T
                }
                throw IllegalArgumentException("Unsupported ViewModel class")
            }
        }
    }
}
