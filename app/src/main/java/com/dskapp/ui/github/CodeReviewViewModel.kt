package com.dskapp.ui.github

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.dskapp.data.github.GitHubApi
import com.dskapp.data.github.CodeDraft
import com.dskapp.data.github.CodeHandler
import com.dskapp.data.github.CodeSpec
import com.dskapp.data.github.DiffHunk
import com.dskapp.data.github.DiffLine
import com.dskapp.data.github.DraftFile
import com.dskapp.data.github.FileChange
import com.dskapp.data.github.GitHubConflict
import com.dskapp.data.github.GitHubRepository
import com.dskapp.data.github.LineDiff
import com.dskapp.data.github.LinkedRepo
import com.dskapp.data.github.SecretGuard
import com.dskapp.data.work.WorkPayload
import com.dskapp.di.ServiceLocator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** What the user kept of one proposed file. The selection survives rotation with this ViewModel. */
data class ReviewFileState(
    val path: String,
    val baseSha: String?,
    val old: String?,
    val new: String?,
    val kind: ReviewFileKind,
    val hunks: List<DiffHunk>,
    val selected: Boolean,
    val chosenHunks: Set<Int>,
    val added: Int,
    val removed: Int,
) {
    val included: Boolean
        get() = if (kind == ReviewFileKind.MODIFIED) chosenHunks.isNotEmpty() else selected
}

enum class ReviewFileKind { NEW, MODIFIED, DELETED }

data class CodeReviewUiState(
    val loading: Boolean = true,
    val draft: CodeDraft? = null,
    val repo: LinkedRepo? = null,
    val accountApi: String? = null,
    val spec: CodeSpec? = null,
    val files: List<ReviewFileState> = emptyList(),
    val busy: Boolean = false,
    val writing: Boolean = false,
    val error: String? = null,
    val conflictPaths: List<String> = emptyList(),
    val prRetryAvailable: Boolean = false,
) {
    val added: Int get() = files.sumOf { it.added }
    val removed: Int get() = files.sumOf { it.removed }
    val selectedCount: Int get() = files.count { it.included }
}

data class CommitOptions(
    val newBranch: Boolean,
    val branch: String,
    val message: String,
    val makePull: Boolean,
    val pullTitle: String,
    val pullBody: String,
)

class CodeReviewViewModel(context: Context, val workId: Long) : ViewModel() {
    private val appContext = context.applicationContext
    private val github = ServiceLocator.github(appContext)
    private val work = ServiceLocator.work(appContext)

    private val _state = MutableStateFlow(CodeReviewUiState())
    val state: StateFlow<CodeReviewUiState> = _state.asStateFlow()

    private val editVersions = mutableMapOf<String, Int>()
    private var lastPullTitle: String? = null
    private var lastPullBody: String? = null

    init {
        load()
    }

    private fun load() {
        viewModelScope.launch {
            try {
                val item = work.observe(workId).first()
                val spec = item?.let {
                    val payload = WorkPayload.decode(it.payload)
                    json.decodeFromString(CodeSpec.serializer(), payload.spec)
                }
                val draft = github.draft(workId)
                val repo = draft?.let { github.store.state.value.repo(it.repoKey) }
                val accountApi = repo?.let { linked ->
                    github.store.state.value.accounts.firstOrNull { it.id == linked.accountId }?.api
                }
                val files = draft?.files?.map { renderFile(it) }.orEmpty()
                _state.value = CodeReviewUiState(
                    loading = false,
                    draft = draft,
                    repo = repo,
                    accountApi = accountApi,
                    spec = spec,
                    files = files,
                    prRetryAvailable = draft?.commit != null && draft.pullUrl == null && draft.pullWanted,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(loading = false, error = failureMessage(e, "변경 내용을 읽지 못했습니다."))
                }
            }
        }
    }

    fun consumeError() = _state.update { it.copy(error = null) }

    fun dismissConflict() = _state.update { it.copy(conflictPaths = emptyList()) }

    fun toggleFile(path: String) {
        if (_state.value.busy) return
        _state.update { current ->
            current.copy(files = current.files.map { file ->
                if (file.path != path) file else when (file.kind) {
                    ReviewFileKind.MODIFIED -> {
                        val chooseAll = file.chosenHunks.size != file.hunks.size
                        file.copy(chosenHunks = if (chooseAll) file.hunks.indices.toSet() else emptySet())
                    }
                    else -> file.copy(selected = !file.selected)
                }
            })
        }
    }

    fun toggleHunk(path: String, index: Int) {
        if (_state.value.busy) return
        _state.update { current ->
            current.copy(files = current.files.map { file ->
                if (file.path != path || file.kind != ReviewFileKind.MODIFIED || index !in file.hunks.indices) {
                    file
                } else {
                    val chosen = if (index in file.chosenHunks) file.chosenHunks - index else file.chosenHunks + index
                    file.copy(chosenHunks = chosen)
                }
            })
        }
    }

    /** Manual text becomes the new proposal; all resulting hunks start selected. */
    fun replaceFile(path: String, text: String) {
        val original = _state.value.files.firstOrNull { it.path == path } ?: return
        if (_state.value.busy || original.new == null || original.kind == ReviewFileKind.DELETED) return
        val version = (editVersions[path] ?: 0) + 1
        editVersions[path] = version
        viewModelScope.launch {
            try {
                val rendered = renderFile(
                    DraftFile(original.path, original.baseSha, original.old, text),
                    selected = true,
                )
                _state.update { current ->
                    if (editVersions[path] != version) current else current.copy(
                        files = current.files.map { if (it.path == path) rendered else it }
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(error = failureMessage(e, "바뀐 부분을 계산하지 못했습니다.")) }
            }
        }
    }

    fun retry(extraInstruction: String, onOpenWork: (Long) -> Unit) {
        if (extraInstruction.isBlank()) {
            _state.update { it.copy(error = "추가 지시를 적어 주세요.") }
            return
        }
        startJob(extraInstruction.trim(), onOpenWork)
    }

    fun recreate(onOpenWork: (Long) -> Unit) = startJob(null, onOpenWork)

    private fun startJob(extraInstruction: String?, onOpenWork: (Long) -> Unit) {
        if (_state.value.busy) return
        val spec = _state.value.spec ?: run {
            _state.update { it.copy(error = "원래 요청을 읽을 수 없어 새 작업을 시작하지 못했습니다.") }
            return
        }
        val draft = _state.value.draft ?: return
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            var newId: Long? = null
            try {
                val request = spec.request + extraInstruction?.let { "\n\n추가 지시: $it" }.orEmpty()
                val newSpec = spec.copy(request = request, files = draft.files.map { it.path })
                val title = "코드 변경: " + request.lineSequence().firstOrNull().orEmpty().take(60)
                newId = work.add(
                    CodeHandler.KIND,
                    title,
                    WorkPayload(spec = newSpec.encode(), title = title),
                )
                _state.update { it.copy(conflictPaths = emptyList()) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(error = failureMessage(e, "새 작업을 시작하지 못했습니다.")) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
            newId?.let(onOpenWork)
        }
    }

    fun generateCommitMessage(onResult: (String) -> Unit) {
        if (_state.value.busy || _state.value.writing) return
        viewModelScope.launch {
            _state.update { it.copy(writing = true) }
            var written: String? = null
            try {
                val selected = selectedFiles()
                require(selected.isNotEmpty()) { "먼저 커밋할 파일이나 부분을 골라 주세요." }
                val current = _state.value
                val repo = current.repo ?: error("연결된 저장소를 찾을 수 없습니다.")
                val material = diffMaterial(selected)
                written = github.write(
                    repo,
                    current.spec?.model,
                    "선택한 코드 변경을 한국어 커밋 메시지로 요약하세요. 첫 줄은 72자 이내로 쓰고, 필요하면 짧은 본문을 덧붙이세요. 마크다운과 설명은 붙이지 마세요.",
                    material,
                )
                require(written.isNotBlank()) { "모델이 빈 커밋 메시지를 보냈습니다." }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(error = failureMessage(e, "커밋 메시지를 쓰지 못했습니다.")) }
            } finally {
                _state.update { it.copy(writing = false) }
            }
            written?.let(onResult)
        }
    }

    fun commit(options: CommitOptions, onCloseSheet: () -> Unit) {
        if (_state.value.busy || _state.value.writing) return
        viewModelScope.launch {
            val before = _state.value.draft ?: return@launch
            if (before.commit != null) {
                _state.update { it.copy(error = "이 변경은 이미 커밋했습니다.") }
                return@launch
            }
            if (options.makePull) {
                lastPullTitle = options.pullTitle
                lastPullBody = options.pullBody
            }
            _state.update { it.copy(busy = true, conflictPaths = emptyList()) }
            var closeSheet = false
            try {
                val repo = _state.value.repo ?: error("연결된 저장소를 찾을 수 없습니다.")
                val target = if (options.newBranch) options.branch.trim() else before.branch
                require(!options.newBranch || isValidBranchName(target)) {
                    "브랜치 이름을 확인해 주세요. 영문, 숫자와 . _ / - 만 쓸 수 있습니다."
                }
                require(options.message.isNotBlank()) { "커밋 메시지를 적어 주세요." }
                require(!options.makePull || options.newBranch) { "변경 요청은 새 브랜치에서만 만들 수 있습니다." }
                require(!options.makePull || options.pullTitle.isNotBlank()) { "변경 요청 제목을 적어 주세요." }

                val selected = selectedFiles()
                require(selected.isNotEmpty()) { "커밋할 변경을 골라 주세요." }
                selected.forEach { selection ->
                    val secret = selection.text?.let(SecretGuard::findSecret)
                    // A match the file had before this change is not something this commit publishes.
                    val old = before.files.firstOrNull { it.path == selection.path }?.old
                    require(secret == null || old?.let(SecretGuard::findSecret) == secret) {
                        "${selection.path}에 $secret 이(가) 들어 있는 것 같습니다. 해당 내용을 지우거나 파일 선택을 해제해 주세요. 커밋하지 않았습니다."
                    }
                }

                val api = github.api(repo)
                if (options.newBranch) prepareBranch(api, repo.fullName, target, before.baseCommit)
                val sha = api.commit(
                    repo.fullName,
                    target,
                    options.message.trim(),
                    selected.map { FileChange(it.path, it.baseSha, it.text) },
                )

                // Block another commit immediately, even if storing the local completion record fails.
                var committed = before.copy(commit = sha, committedTo = target, pullWanted = options.makePull)
                _state.update { it.copy(draft = committed, prRetryAvailable = options.makePull) }
                closeSheet = true
                val recorded = try {
                    github.saveDraft(workId, committed)
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _state.update {
                        it.copy(
                            error = "커밋은 GitHub에 올라갔지만 완료 기록을 저장하지 못했습니다. 같은 변경을 다시 커밋하지 마세요." +
                                if (options.makePull) " 변경 요청은 아직 만들지 않았습니다." else ""
                        )
                    }
                    false
                }

                if (recorded && options.makePull) {
                    try {
                        val pull = api.createPull(
                            repo.fullName,
                            options.pullTitle.trim(),
                            options.pullBody.trim(),
                            target,
                            repo.defaultBranch,
                        )
                        committed = committed.copy(pullUrl = pull.url)
                        _state.update {
                            it.copy(draft = committed, prRetryAvailable = false, error = "커밋과 변경 요청을 GitHub에 올렸습니다.")
                        }
                        try {
                            github.saveDraft(workId, committed)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            _state.update {
                                it.copy(error = "커밋과 변경 요청은 완료했지만 완료 기록을 저장하지 못했습니다.")
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        _state.update {
                            it.copy(
                                prRetryAvailable = true,
                                error = "커밋은 GitHub에 올라갔고 변경 요청만 만들지 못했습니다. ${failureMessage(e, "잠시 후 다시 시도해 주세요.")}",
                            )
                        }
                    }
                } else if (recorded) {
                    _state.update { it.copy(error = "커밋을 GitHub에 올렸습니다.") }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: GitHubConflict) {
                closeSheet = true
                _state.update {
                    it.copy(
                        conflictPaths = e.paths,
                        error = "파일이 그 사이에 바뀌어 커밋하지 않았습니다.",
                    )
                }
            } catch (e: Exception) {
                _state.update { it.copy(error = failureMessage(e, "커밋하지 못했습니다.")) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
            if (closeSheet) onCloseSheet()
        }
    }

    /** Makes the branch, or goes on with the empty one an earlier failed try left behind. */
    private suspend fun prepareBranch(api: GitHubApi, repo: String, branch: String, base: String) {
        val head = try {
            api.head(repo, branch)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (head == null) return api.createBranch(repo, branch, base)
        require(head == base) {
            "브랜치 $branch 이(가) 이미 있고 다른 커밋이 들어 있습니다. 앞서 누른 커밋이 올라갔을 수 있으니 GitHub에서 확인하고, 아니면 브랜치 이름을 바꿔 주세요."
        }
    }

    /** Retries only pull request creation; the persisted commit is never repeated. */
    fun retryPull() {
        if (_state.value.busy) return
        viewModelScope.launch {
            val before = _state.value.draft ?: return@launch
            val commit = before.commit ?: return@launch
            val branch = before.committedTo ?: return@launch
            if (before.pullUrl != null) return@launch
            _state.update { it.copy(busy = true) }
            try {
                val repo = _state.value.repo ?: error("연결된 저장소를 찾을 수 없습니다.")
                val title = lastPullTitle?.takeIf { it.isNotBlank() }
                    ?: before.summary.lineSequence().firstOrNull().orEmpty().take(72)
                val body = lastPullBody ?: before.summary
                val api = github.api(repo)
                // The first try may have arrived although its answer did not.
                val pull = api.pulls(repo.fullName).firstOrNull { it.head.substringAfter(':') == branch } ?: api.createPull(
                    repo.fullName,
                    title,
                    body,
                    branch,
                    repo.defaultBranch,
                )
                val updated = before.copy(pullUrl = pull.url)
                _state.update {
                    it.copy(draft = updated, prRetryAvailable = false, error = "변경 요청을 만들었습니다. 커밋 $commit 은 그대로입니다.")
                }
                try {
                    github.saveDraft(workId, updated)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _state.update { it.copy(error = "변경 요청은 만들었지만 완료 기록을 저장하지 못했습니다.") }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        prRetryAvailable = true,
                        error = failureMessage(e, "변경 요청을 다시 만들지 못했습니다. 커밋은 이미 끝났습니다."),
                    )
                }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    private data class SelectedFile(
        val path: String,
        val baseSha: String?,
        val old: String?,
        val text: String?,
    )

    private suspend fun selectedFiles(): List<SelectedFile> {
        val snapshot = _state.value.files
        return withContext(Dispatchers.Default) {
            snapshot.mapNotNull { file ->
                when (file.kind) {
                    ReviewFileKind.NEW -> if (file.selected) {
                        SelectedFile(file.path, file.baseSha, null, file.new)
                    } else null
                    ReviewFileKind.DELETED -> if (file.selected) {
                        SelectedFile(file.path, file.baseSha, file.old, null)
                    } else null
                    ReviewFileKind.MODIFIED -> {
                        if (file.chosenHunks.isEmpty()) return@mapNotNull null
                        val text = LineDiff.apply(file.old.orEmpty(), file.new.orEmpty(), file.chosenHunks)
                        if (text == file.old.orEmpty()) null else SelectedFile(file.path, file.baseSha, file.old, text)
                    }
                }
            }
        }
    }

    private fun diffMaterial(selected: List<SelectedFile>): String = buildString {
        appendLine("커밋할 파일 ${selected.size}개:")
        selected.forEach { appendLine(it.path) }
        selected.forEach { file ->
            appendLine()
            appendLine("파일: ${file.path}")
            val hunks = LineDiff.hunks(file.old.orEmpty(), file.text.orEmpty())
            hunks.forEach { hunk ->
                hunk.lines.forEach { line ->
                    val prefix = when (line.kind) {
                        DiffLine.Kind.SAME -> " "
                        DiffLine.Kind.ADDED -> "+"
                        DiffLine.Kind.REMOVED -> "-"
                    }
                    appendLine(prefix + line.text)
                }
            }
        }
    }.take(MAX_DIFF_MATERIAL)

    private suspend fun renderFile(draft: DraftFile, selected: Boolean = true): ReviewFileState =
        withContext(Dispatchers.Default) {
            val kind = when {
                draft.old == null && draft.new != null -> ReviewFileKind.NEW
                draft.new == null -> ReviewFileKind.DELETED
                else -> ReviewFileKind.MODIFIED
            }
            val hunks = if (kind == ReviewFileKind.MODIFIED) {
                LineDiff.hunks(draft.old.orEmpty(), draft.new.orEmpty())
            } else emptyList()
            val added = when (kind) {
                ReviewFileKind.NEW -> lineCount(draft.new.orEmpty())
                else -> hunks.sumOf { hunk -> hunk.lines.count { it.kind == DiffLine.Kind.ADDED } }
            }
            val removed = when (kind) {
                ReviewFileKind.DELETED -> lineCount(draft.old.orEmpty())
                else -> hunks.sumOf { hunk -> hunk.lines.count { it.kind == DiffLine.Kind.REMOVED } }
            }
            ReviewFileState(
                path = draft.path,
                baseSha = draft.baseSha,
                old = draft.old,
                new = draft.new,
                kind = kind,
                hunks = hunks,
                selected = selected,
                chosenHunks = if (kind == ReviewFileKind.MODIFIED && selected) hunks.indices.toSet() else emptySet(),
                added = added,
                removed = removed,
            )
        }

    companion object {
        private const val MAX_DIFF_MATERIAL = 30_000
        private val json = Json { ignoreUnknownKeys = true }

        fun factory(context: Context, workId: Long): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    require(modelClass.isAssignableFrom(CodeReviewViewModel::class.java))
                    @Suppress("UNCHECKED_CAST")
                    return CodeReviewViewModel(context.applicationContext, workId) as T
                }
            }

        fun isValidBranchName(name: String): Boolean {
            if (name.isBlank() || name.length > 200 || !name.all { it.isLetterOrDigit() && it.code < 128 || it in "._/-" }) {
                return false
            }
            if (name.startsWith('/') || name.endsWith('/') || name.endsWith('.') || "//" in name || ".." in name || "@{" in name) {
                return false
            }
            return name.split('/').none { part ->
                part.isEmpty() || part.startsWith('.') || part.startsWith('-') || part.endsWith(".lock")
            }
        }

        private fun lineCount(text: String): Int = if (text.isEmpty()) 0 else text.split('\n').size

        private fun failureMessage(error: Exception, fallback: String): String =
            error.message?.takeIf { it.isNotBlank() }?.take(500) ?: fallback
    }
}
