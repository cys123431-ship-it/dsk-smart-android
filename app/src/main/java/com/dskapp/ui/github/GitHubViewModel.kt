package com.dskapp.ui.github

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.dskapp.data.github.GitHubRepository
import com.dskapp.data.github.GitHubState
import com.dskapp.data.github.LinkedRepo
import com.dskapp.data.github.Repo
import com.dskapp.data.github.SendScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Result of the "계정 연결" dialog. */
data class AddAccountState(
    val busy: Boolean = false,
    val error: String? = null,
    val done: Boolean = false,
)

/** Repository picker for one account; pages are added as the list is scrolled. */
data class PickerState(
    val accountId: String? = null,
    val items: List<Repo> = emptyList(),
    val page: Int = 0,
    val loading: Boolean = false,
    val end: Boolean = false,
    val error: String? = null,
)

class GitHubViewModel(private val github: GitHubRepository) : ViewModel() {

    val state: StateFlow<GitHubState> = github.store.state

    private val _addAccount = MutableStateFlow(AddAccountState())
    val addAccount: StateFlow<AddAccountState> = _addAccount.asStateFlow()

    private val _picker = MutableStateFlow(PickerState())
    val picker: StateFlow<PickerState> = _picker.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    fun consumeMessage() {
        _message.value = null
    }

    /** Checks the token with GitHub and stores it encrypted on this phone. */
    fun connect(token: String, api: String) {
        if (_addAccount.value.busy) return
        _addAccount.value = AddAccountState(busy = true)
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { github.addAccount(token, api) }
                _addAccount.value = AddAccountState(done = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _addAccount.value = AddAccountState(error = e.message ?: "계정을 연결하지 못했습니다.")
            }
        }
    }

    fun clearAddAccount() {
        if (!_addAccount.value.busy) _addAccount.value = AddAccountState()
    }

    fun disconnect(accountId: String) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { github.store.removeAccount(accountId) }
                if (_picker.value.accountId == accountId) _picker.value = PickerState()
                _message.value = "계정을 끊었습니다. 토큰도 이 앱에서 지웠습니다."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _message.value = e.message ?: "계정을 끊지 못했습니다."
            }
        }
    }

    fun unlink(key: String) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { github.store.unlink(key) }
                _message.value = "저장소 연결을 해제했습니다."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _message.value = e.message ?: "연결을 해제하지 못했습니다."
            }
        }
    }

    /** Links [repo] and reports its key so the caller can open it. */
    fun link(accountId: String, repo: Repo, onLinked: (String) -> Unit) {
        val existing = github.store.state.value.repo("$accountId/${repo.fullName}")
        if (existing != null) {
            _picker.value = PickerState()
            onLinked(existing.key)
            return
        }
        val linked = LinkedRepo(
            accountId = accountId,
            fullName = repo.fullName,
            isPrivate = repo.isPrivate,
            defaultBranch = repo.defaultBranch,
            scope = if (repo.isPrivate) SendScope.NONE else SendScope.ALL,
        )
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { github.store.link(linked) }
                _picker.value = PickerState()
                onLinked(linked.key)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _message.value = e.message ?: "저장소를 연결하지 못했습니다."
            }
        }
    }

    fun openPicker(accountId: String) {
        if (_picker.value.accountId == accountId) return
        _picker.value = PickerState(accountId = accountId, loading = true)
        loadPage(accountId, 1)
    }

    fun closePicker() {
        _picker.value = PickerState()
    }

    fun loadMore() {
        val current = _picker.value
        val accountId = current.accountId ?: return
        if (current.loading || current.end) return
        loadPage(accountId, current.page + 1)
    }

    private fun loadPage(accountId: String, page: Int) {
        _picker.value = _picker.value.copy(loading = true, error = null)
        viewModelScope.launch {
            try {
                val repos = withContext(Dispatchers.IO) { github.api(accountId).repos(page) }
                if (_picker.value.accountId != accountId) return@launch
                val current = _picker.value
                _picker.value = current.copy(
                    items = (current.items + repos).distinctBy { it.fullName },
                    page = page,
                    loading = false,
                    end = repos.size < PAGE_SIZE,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (_picker.value.accountId == accountId) {
                    _picker.value = _picker.value.copy(
                        loading = false,
                        error = e.message ?: "저장소 목록을 불러오지 못했습니다.",
                    )
                }
            }
        }
    }

    companion object {
        private const val PAGE_SIZE = 100

        fun factory(github: GitHubRepository): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = GitHubViewModel(github) as T
        }
    }
}
