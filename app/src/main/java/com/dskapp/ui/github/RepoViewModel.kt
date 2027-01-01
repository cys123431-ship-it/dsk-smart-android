package com.dskapp.ui.github

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.dskapp.data.chat.ChatRepository
import com.dskapp.data.chat.ConversationEntity
import com.dskapp.data.github.Branch
import com.dskapp.data.github.CodeHandler
import com.dskapp.data.github.CodeSpec
import com.dskapp.data.github.GitHubApi
import com.dskapp.data.github.GitHubRepository
import com.dskapp.data.github.LinkedRepo
import com.dskapp.data.github.SendNotAllowed
import com.dskapp.data.github.SendScope
import com.dskapp.data.library.LibraryRepository
import com.dskapp.data.settings.ServerPresets
import com.dskapp.data.settings.SettingsRepository
import com.dskapp.data.work.WorkPayload
import com.dskapp.data.work.WorkRunner
import com.dskapp.di.ServiceLocator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

class RepoViewModel(
    private val github: GitHubRepository,
    private val work: WorkRunner,
    private val chats: ChatRepository,
    private val settings: SettingsRepository,
    val library: LibraryRepository,
    val repoKey: String,
) : ViewModel() {

    val repo: StateFlow<LinkedRepo?> = github.store.state
        .map { it.repo(repoKey) }
        .distinctUntilChanged()
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            github.store.state.value.repo(repoKey),
        )

    private val _branch = MutableStateFlow(
        github.store.state.value.repo(repoKey)?.defaultBranch ?: "main",
    )
    val branch: StateFlow<String> = _branch.asStateFlow()

    private val _model = MutableStateFlow(initialModel())
    val model: StateFlow<String> = _model.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val _branches = MutableStateFlow<List<Branch>>(emptyList())
    val branches: StateFlow<List<Branch>> = _branches.asStateFlow()

    private val _refreshVersion = MutableStateFlow(0)
    val refreshVersion: StateFlow<Int> = _refreshVersion.asStateFlow()

    private val _selectedFiles = MutableStateFlow<List<String>>(emptyList())
    val selectedFiles: StateFlow<List<String>> = _selectedFiles.asStateFlow()

    private val _askRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val askRequests: SharedFlow<Unit> = _askRequests.asSharedFlow()

    val conversations: StateFlow<List<ConversationEntity>> = chats.observeConversations()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val appSettings: StateFlow<SettingsRepository.AppSettings> = settings.state

    private val running = AtomicInteger(0)

    fun api(): GitHubApi = github.api(currentRepo())

    fun launch(block: suspend CoroutineScope.() -> Unit): Job = viewModelScope.launch {
        running.incrementAndGet()
        _busy.value = true
        try {
            block()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            say(e.message ?: "문제가 생겼습니다. 잠시 뒤에 다시 시도해 주세요.")
        } finally {
            if (running.decrementAndGet() == 0) _busy.value = false
        }
    }

    fun say(text: String) {
        _messages.tryEmit(text)
    }

    suspend fun startCode(
        request: String,
        files: List<String> = emptyList(),
        material: String = "",
        analyseOnly: Boolean = false,
        model: String? = null,
        branch: String? = null,
    ): Long? {
        val linked = repo.value
        if (linked == null) {
            say("저장소 연결을 찾을 수 없습니다.")
            return null
        }
        val chosenModel = model ?: _model.value
        try {
            github.checkMaySend(linked, chosenModel)
        } catch (e: SendNotAllowed) {
            say(e.message ?: "이 저장소의 내용을 AI에 보낼 수 없습니다.")
            return null
        }
        val title = request.lineSequence().firstOrNull().orEmpty()
            .trim().take(40).ifBlank { "코드 부탁" }
        val spec = CodeSpec(
            repoKey = repoKey,
            branch = branch ?: _branch.value,
            request = request,
            model = chosenModel,
            files = files.distinct(),
            material = material,
            analyseOnly = analyseOnly,
        )
        return work.add(
            CodeHandler.KIND,
            title = title,
            payload = WorkPayload(spec = spec.encode()),
        )
    }

    suspend fun write(instruction: String, material: String): String =
        github.write(currentRepo(), _model.value, instruction, material)

    fun setModel(key: String) {
        _model.value = key
    }

    fun selectBranch(name: String) {
        if (name.isBlank() || name == _branch.value) return
        _branch.value = name
        _selectedFiles.value = emptyList()
    }

    fun refresh(announce: Boolean = false): Job = launch {
        val linked = currentRepo()
        _branches.value = github.api(linked).branches(linked.fullName)
        _refreshVersion.value += 1
        if (announce) say("저장소를 새로 읽었습니다.")
    }

    fun createBranch(name: String): Job = launch {
        val clean = name.trim()
        require(clean.isNotEmpty()) { "브랜치 이름을 입력해 주세요." }
        val linked = currentRepo()
        val remote = github.api(linked)
        val from = remote.head(linked.fullName, _branch.value)
        remote.createBranch(linked.fullName, clean, from)
        _branch.value = clean
        _selectedFiles.value = emptyList()
        _branches.value = remote.branches(linked.fullName)
        _refreshVersion.value += 1
        say("새 브랜치를 만들었습니다.")
    }

    fun setScope(scope: SendScope) {
        launch {
            withContext(Dispatchers.IO) {
                github.store.change(repoKey) { it.copy(scope = scope) }
            }
        }
    }

    fun setServerAllowed(serverId: String, allowed: Boolean) {
        launch {
            withContext(Dispatchers.IO) {
                github.store.change(repoKey) { linked ->
                    linked.copy(
                        allowedServers = if (allowed) {
                            linked.allowedServers + serverId
                        } else {
                            linked.allowedServers - serverId
                        },
                    )
                }
            }
        }
    }

    fun connectConversation(conversationId: Long) {
        launch {
            withContext(Dispatchers.IO) {
                github.store.connect(conversationId, repoKey)
            }
            say("대화방을 저장소에 연결했습니다.")
        }
    }

    fun connectNewConversation() {
        launch {
            val id = chats.createConversation(currentRepo().fullName)
            withContext(Dispatchers.IO) {
                github.store.connect(id, repoKey)
            }
            say("새 대화를 만들고 저장소에 연결했습니다.")
        }
    }

    fun disconnectConversation(conversationId: Long) {
        launch {
            withContext(Dispatchers.IO) {
                github.store.connect(conversationId, null)
            }
            say("대화방 연결을 해제했습니다.")
        }
    }

    fun toggleFile(path: String) {
        _selectedFiles.value = if (path in _selectedFiles.value) {
            _selectedFiles.value - path
        } else {
            _selectedFiles.value + path
        }
    }

    fun removeFile(path: String) {
        _selectedFiles.value = _selectedFiles.value - path
    }

    fun clearFiles() {
        _selectedFiles.value = emptyList()
    }

    fun requestAsk(path: String? = null) {
        if (path != null && path !in _selectedFiles.value) {
            _selectedFiles.value = _selectedFiles.value + path
        }
        _askRequests.tryEmit(Unit)
    }

    private fun currentRepo(): LinkedRepo =
        repo.value ?: error("저장소 연결을 찾을 수 없습니다.")

    private fun initialModel(): String {
        val state = settings.state.value
        if (state.model != ServerPresets.AUTO_MODEL) return state.model
        return state.knownModels.firstOrNull {
            it.isNotBlank() && it != ServerPresets.AUTO_MODEL
        }.orEmpty()
    }

    companion object {
        fun factory(context: Context, repoKey: String): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    val app = context.applicationContext
                    return RepoViewModel(
                        github = ServiceLocator.github(app),
                        work = ServiceLocator.work(app),
                        chats = ServiceLocator.chats(app),
                        settings = ServiceLocator.settings(app),
                        library = ServiceLocator.library(app),
                        repoKey = repoKey,
                    ) as T
                }
            }
    }
}
